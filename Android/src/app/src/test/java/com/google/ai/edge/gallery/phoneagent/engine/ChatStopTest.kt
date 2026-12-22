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

import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.markInitialized
import com.google.ai.edge.gallery.ui.llmchat.LlmChatModelHelper
import com.google.ai.edge.gallery.ui.llmchat.LlmModelInstance
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ToolManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stop and reset in the chats, with LiteRT-LM's own classes and no native engine behind them. */
class ChatStopTest {
  private val conversation = Conversation(1L, ToolManager(), true, false)
  private val instance = LlmModelInstance(engine = Engine(EngineConfig(modelPath = "/none")), conversation = conversation)
  private val model = Model(name = "test").also { it.markInitialized(instance) }

  @Test
  fun stopDoesNotWaitForAResetThatHoldsTheLock() {
    instance.startTurn(conversation)
    val held = CountDownLatch(1)
    val release = CountDownLatch(1)
    val reset = thread { synchronized(instance.conversationLock) { held.countDown(); release.await(10, TimeUnit.SECONDS) } }
    assertTrue(held.await(5, TimeUnit.SECONDS))
    // The main thread calls this; the reset may need the main thread to finish.
    val stop = thread { LlmChatModelHelper.stopResponse(model) }
    stop.join(2_000)
    val waited = stop.isAlive
    release.countDown()
    reset.join(5_000)
    instance.runningTurn?.end()
    assertFalse("Stop waited for the lock", waited)
  }

  /** Without the native library both fail once they touch the conversation, which is when they end. */
  @Test
  fun resetAndCleanUpTouchTheConversationOnlyAfterItsTurnHasEnded() {
    val closers =
      listOf<() -> Unit>(
        { LlmChatModelHelper.resetConversationOrThrow(model = model) },
        { LlmChatModelHelper.cleanUp(model = model, onDone = {}) },
      )
    for (close in closers) {
      val turn = instance.startTurn(conversation)
      val closer = thread { runCatching(close) }
      Thread.sleep(300)
      assertTrue("closed under a running tool", closer.isAlive && conversation.isAlive)
      turn.end()
      closer.join(5_000)
      assertFalse(closer.isAlive)
    }
  }
}
