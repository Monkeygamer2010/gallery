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

package com.google.ai.edge.gallery.phoneagent.confirm

import android.content.ContextWrapper
import com.google.ai.edge.gallery.agent.AgentExecutionContext
import com.google.ai.edge.gallery.agent.AgentRequest
import com.google.ai.edge.gallery.agent.AgentRuntimeConfig
import com.google.ai.edge.gallery.agent.DefaultAgentRuntimeExecutor
import com.google.ai.edge.gallery.agent.sessions.LlmSessionManager
import com.google.ai.edge.gallery.data.DataStoreRepository
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.mcp.McpServersProvider
import com.google.ai.edge.gallery.proto.Skill
import com.google.ai.edge.gallery.skills.SkillsProvider
import com.google.ai.edge.gallery.tools.AskInfoToolAction
import com.google.ai.edge.gallery.tools.AskMcpToolCallPermissionAction
import com.google.ai.edge.gallery.tools.AskSensitiveDataPermissionAction
import com.google.ai.edge.gallery.tools.CallJsToolAction
import com.google.ai.edge.gallery.tools.LoadSkillTool
import com.google.ai.edge.gallery.tools.RequestPermissionToolAction
import com.google.ai.edge.gallery.tools.RunIntentTool
import com.google.ai.edge.gallery.tools.RunJsTool
import com.google.ai.edge.gallery.tools.RunMcpTool
import com.google.ai.edge.gallery.tools.RuntimeToolDispatcher
import com.google.ai.edge.gallery.tools.RuntimeToolsProvider
import com.google.ai.edge.gallery.tools.SensitiveDataGuard
import com.google.ai.edge.gallery.tools.SensitiveDataRequest
import com.google.ai.edge.gallery.tools.SensitiveDataType
import com.google.ai.edge.gallery.tools.ToolAction
import com.google.ai.edge.gallery.tools.ToolActionName
import com.google.ai.edge.gallery.tools.ToolDefinition
import com.google.ai.edge.gallery.tools.ToolExecutionContext
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** After Stop no tool of the turn starts, and no question of it can be answered any more. */
class ToolTurnTest {
  private val scope = CoroutineScope(Dispatchers.Default)
  private val channel = Channel<ToolAction>(Channel.UNLIMITED)

  @After fun tearDown() = scope.cancel()

  private var skillsAsked = 0

  private val skills =
    object : SkillsProvider {
      private val calendar =
        Skill.newBuilder()
          .setName("read-calendar-events")
          .setBuiltIn(true)
          .setInstructions("intent `read_calendar_events`")
          .setSelected(true)
          .build()

      override suspend fun loadSkills(defaultDisabledSkills: Set<String>) {}

      override suspend fun getAvailableSkills() = listOf(calendar).also { skillsAsked++ }

      override suspend fun loadSkill(skillName: String) = calendar.also { skillsAsked++ }
    }

  private val tool = RunIntentTool(ContextWrapper(null), skills)

  /** What the engine does: calls the tool on a thread of its own. */
  private fun callTool(): CompletableFuture<Map<String, String>> =
    CompletableFuture.supplyAsync { tool.runIntent("read_calendar_events", "{}") }

  private fun assertStopped(call: CompletableFuture<*>) {
    try {
      fail("the tool went on: ${call.get(5, TimeUnit.SECONDS)}")
    } catch (e: Exception) {
      assertTrue("$e", generateSequence<Throwable>(e) { it.cause }.any { it is CancellationException })
    }
  }

  private fun nextQuestion() = runBlocking { withTimeout(5_000) { channel.receive() } } as ConfirmToolCallAction

  /** Every tool of the chat, not only the one the other tests use. */
  @Test
  fun aToolWithoutARunningTurnDoesNotStart() {
    val noStorage =
      Proxy.newProxyInstance(javaClass.classLoader, arrayOf(DataStoreRepository::class.java)) { _, method, _ ->
        throw AssertionError("a stopped tool used stored data (${method.name})")
      } as DataStoreRepository
    val noServers =
      object : McpServersProvider {
        override val mcpServers
          get() = throw AssertionError("a stopped tool looked for a server")
      }
    val js = RunJsTool(skills, noStorage, isNetworkAllowed = { true })
    val mcp = RunMcpTool(noServers, skills, "t")
    val load = LoadSkillTool(skills)
    val calls =
      listOf<Pair<ToolDefinition, () -> Any>>(
        tool to { tool.runIntent("read_calendar_events", "{}") },
        js to { js.runJs("read-calendar-events", "index.html", "{}") },
        mcp to { mcp.runMcpTool("https://mcp.example", "tool", "{}") },
        load to { load.loadSkill("read-calendar-events") },
      )
    val ended = Job().apply { cancel() }
    for ((definition, call) in calls) {
      for (turn in listOf(null, ended)) {
        definition.executionContext = ToolExecutionContext("t", SensitiveDataGuard(), channel, turnJob = turn)
        assertStopped(CompletableFuture.supplyAsync { call() })
      }
      definition.executionContext = null
      assertStopped(CompletableFuture.supplyAsync { call() })
    }
    assertTrue("nobody was asked", channel.isEmpty)
    assertEquals(0, skillsAsked)
  }

  @Test
  fun stopEndsAToolThatWaitsForTheOwnerAndWithdrawsItsQuestion() {
    val turn = SupervisorJob()
    tool.executionContext = ToolExecutionContext("t", SensitiveDataGuard(), channel.forTurn(turn), turnJob = turn)
    val call = callTool()
    val question = nextQuestion()
    assertFalse(question.result.isCompleted)
    turn.cancel()
    assertStopped(call)
    runBlocking { withTimeout(5_000) { question.result.join() } }
    assertTrue(question.result.isCancelled)
    assertFalse("a tap that comes too late changes nothing", question.result.complete(true))
  }

  @Test
  fun everyActionAToolWaitsForCanBeWithdrawn() {
    val actions =
      listOf(
        ConfirmToolCallAction("t", "d"),
        AskSensitiveDataPermissionAction(SensitiveDataRequest.Read(SensitiveDataType.CALENDAR, "")),
        AskMcpToolCallPermissionAction("https://mcp.example", "tool", "{}"),
        RequestPermissionToolAction("p"),
        AskInfoToolAction("t", "f"),
        CallJsToolAction("https://skill.example", "{}"),
      )
    for (action in actions) assertNotNull("${action.name}", action.answer)
    assertEquals("a new kind of action needs an entry in ToolTurn.kt", ToolActionName.entries.toSet(), actions.map { it.name }.toSet())
  }

  /** The real executor with a session manager that only starts the turn: the test is the engine. */
  @Test
  fun theChatsToolsEndWithStopResetCleanUpAndTheTurnItself() {
    val endings =
      listOf<Pair<String, (DefaultAgentRuntimeExecutor, (String, Boolean, String?) -> Unit) -> Unit>>(
        "stop" to { executor, _ -> executor.interrupt() },
        "reset" to { executor, _ -> runBlocking { executor.resetSession(config) } },
        "clean-up" to { executor, _ -> executor.cleanUp {} },
        "end" to { _, result -> result("", true, null) },
      )
    for ((name, end) in endings) {
      val started = CompletableFuture<(String, Boolean, String?) -> Unit>()
      val executor = executor(started)
      runBlocking { executor.resetSession(config) }
      assertStopped(callTool()) // no turn yet
      val stream = scope.launch {
        executor.executeStream(AgentExecutionContext(), AgentRequest("q", metadata = mapOf(AgentRequest.SESSION_ID to "s"))).collect {}
      }
      val result = started.get(5, TimeUnit.SECONDS)
      val call = callTool()
      val question = nextQuestion()
      end(executor, result)
      assertStopped(call)
      runBlocking { withTimeout(5_000) { question.result.join() } }
      assertTrue(name, question.result.isCancelled)
      assertStopped(callTool())
      assertTrue("$name: a new question", channel.isEmpty)
      stream.cancel()
    }
  }

  private val config = AgentRuntimeConfig(model = Model(name = "test"), taskId = "t", sessionId = "s", actionChannel = channel)

  private fun executor(started: CompletableFuture<(String, Boolean, String?) -> Unit>): DefaultAgentRuntimeExecutor {
    val sessions =
      Proxy.newProxyInstance(javaClass.classLoader, arrayOf(LlmSessionManager::class.java)) { _, method, args ->
        when (method.name) {
          "getActiveSessionId" -> "s"
          "generateResponse" -> {
            @Suppress("UNCHECKED_CAST")
            started.complete(args.first { it is Function3<*, *, *, *> } as (String, Boolean, String?) -> Unit)
            Unit
          }
          else -> Unit
        }
      } as LlmSessionManager
    return DefaultAgentRuntimeExecutor(skills, RuntimeToolsProvider(listOf(tool)), RuntimeToolDispatcher(), sessions)
  }
}
