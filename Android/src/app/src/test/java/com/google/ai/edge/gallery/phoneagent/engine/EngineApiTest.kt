/*
 * Copyright 2026 The PhoneAgent Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.google.ai.edge.gallery.phoneagent.engine

import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.ToolManager
import com.google.ai.edge.litertlm.tool
import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the fork relies on in LiteRT-LM's Java side; check these again at every version bump. */
class EngineApiTest {
  /**
   * LiteRT-LM 0.21.0 ships ModelSync, which can download a model update over HTTP
   * (java.net.HttpURLConnection) when an app calls it. Nothing may: a model changes only through
   * the app's own downloader, after a tap. Every class file that names it is searched for, in the
   * app and in every library, by its JVM name and by the name reflection would use.
   */
  @Test
  fun nothingCanCallTheEnginesModelDownloader() {
    val names = listOf("litertlm/ModelSync", "litertlm.ModelSync", "litertlm/RangeFetcher", "litertlm.RangeFetcher")
    fun names(bytes: ByteArray) = String(bytes, Charsets.ISO_8859_1).let { text -> names.any { it in text } }
    var classes = 0
    var engineClasses = 0
    val callers = mutableListOf<String>()
    fun check(name: String, bytes: () -> ByteArray) {
      if (!name.endsWith(".class")) return
      classes++
      if (name.startsWith("com/google/ai/edge/litertlm/")) engineClasses++
      // This test names them too.
      else if (!name.startsWith("com/google/ai/edge/gallery/phoneagent/engine/EngineApiTest") && names(bytes())) callers += name
    }
    for (entry in System.getProperty("java.class.path").split(File.pathSeparator).map(::File)) {
      if (entry.isDirectory) {
        entry.walkTopDown().filter { it.isFile }.forEach { file ->
          check(file.relativeTo(entry).invariantSeparatorsPath) { file.readBytes() }
        }
      } else if (entry.isFile && entry.extension == "jar") {
        ZipFile(entry).use { zip ->
          for (e in zip.entries()) check(e.name) { zip.getInputStream(e).use { it.readBytes() } }
        }
      }
    }
    assertTrue("the scan saw the app and its libraries ($classes)", classes > 10_000)
    assertTrue("the scan saw the engine ($engineClasses)", engineClasses > 50)
    assertEquals(emptyList<String>(), callers)
  }

  /**
   * Since 0.21.0 the engine constrains tool calls with an LLGuidance grammar, but only in a
   * conversation created while this flag is on. Phone Agent never turns it on: the model writes its
   * tool call freely, the engine parses it, and Phone Agent's own code checks it.
   */
  @OptIn(ExperimentalApi::class)
  @Test
  fun toolCallsAreNotConstrainedUnlessACallerAsks() {
    assertFalse(ExperimentalFlags.enableConversationConstrainedDecoding)
    assertFalse("a response format would add a grammar too", ConversationConfig().enableResponseFormat)
  }

  /**
   * Why Stop is repeated until the turn ends (RunningTurn): since 0.21.0 a tool runs after the engine
   * has finished its own task, so there is nothing to cancel while it runs. If this changes, look at
   * RunningTurn and ToolTurn again.
   */
  @Test
  fun toolsRunAfterTheEnginesTaskHasEnded() {
    val ran = mutableListOf<String>()
    val spec =
      object : OpenApiTool {
        override fun getToolDescriptionJsonString() = """{"name":"look","description":"","parameters":{"type":"object","properties":{}}}"""

        override fun execute(paramsJsonString: String): String = "{}".also { ran += "tool" }
      }
    val conversation = Conversation(1L, ToolManager(listOf(tool(spec))), true, false)
    val callbackClass = Class.forName("com.google.ai.edge.litertlm.Conversation\$JniMessageCallbackImpl")
    val constructor = callbackClass.declaredConstructors.minBy { it.parameterCount }.apply { isAccessible = true }
    val listener =
      object : MessageCallback {
        override fun onMessage(message: Message) = Unit

        override fun onDone() = Unit

        override fun onError(throwable: Throwable) = Unit
      }
    val callback = constructor.newInstance(conversation, listener, null, null, null, null, null, "{}", null)
    val call = """{"role":"model","tool_calls":[{"type":"function","function":{"name":"look","arguments":{}}}]}"""
    callbackClass.getMethod("onMessage", String::class.java).invoke(callback, call)
    assertEquals("not while the engine's task runs", emptyList<String>(), ran)
    // Sending the tool's answer needs the native library, so this fails after the tool has run.
    runCatching { callbackClass.getMethod("onDone", String::class.java).invoke(callback, "") }
    assertEquals(listOf("tool"), ran)
  }
}
