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
import com.google.ai.edge.gallery.data.DataStoreRepository
import com.google.ai.edge.gallery.proto.Skill
import com.google.ai.edge.gallery.skills.SkillsProvider
import com.google.ai.edge.gallery.tools.AskSensitiveDataPermissionAction
import com.google.ai.edge.gallery.tools.RunIntentTool
import com.google.ai.edge.gallery.tools.RunJsTool
import com.google.ai.edge.gallery.tools.SensitiveDataDecision
import com.google.ai.edge.gallery.tools.SensitiveDataGuard
import com.google.ai.edge.gallery.tools.SensitiveDataRequest
import com.google.ai.edge.gallery.tools.ToolAction
import com.google.ai.edge.gallery.tools.ToolExecutionContext
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Upstream 1.0.25 added its own consent prompts to Agent Chat's tools, some of which can be allowed
 * for a whole conversation. These run the real tools and check that the fork's per-call
 * confirmations and network switch still apply, and that upstream's prompts were not lost.
 */
class AgentToolConfirmationTest {
  private val scope = CoroutineScope(Dispatchers.Default)
  private val asked = CopyOnWriteArrayList<String>()

  @After fun tearDown() = scope.cancel()

  /** Answers every prompt a tool sends and records which ones came, in order. */
  private fun context(
    guard: SensitiveDataGuard = SensitiveDataGuard(),
    ownerAllows: Boolean,
    upstream: SensitiveDataDecision = SensitiveDataDecision.DENY,
  ): ToolExecutionContext {
    val channel = Channel<ToolAction>(Channel.UNLIMITED)
    scope.launch {
      for (action in channel) {
        when (action) {
          is ConfirmToolCallAction -> {
            asked += "ours: ${action.title}"
            action.result.complete(ownerAllows)
          }
          is AskSensitiveDataPermissionAction -> {
            asked += "upstream: ${action.request::class.simpleName}"
            action.result.complete(upstream)
          }
          else -> asked += "other: ${action.name}"
        }
      }
    }
    return ToolExecutionContext(taskId = "t", sensitiveDataGuard = guard, actionChannel = channel, turnJob = Job())
  }

  private fun skills(vararg skills: Skill) =
    object : SkillsProvider {
      override suspend fun loadSkills(defaultDisabledSkills: Set<String>) {}

      override suspend fun getAvailableSkills() = skills.toList()

      override suspend fun loadSkill(skillName: String) = skills.firstOrNull { it.name == skillName }
    }

  private fun skill(name: String, builtIn: Boolean = true, instructions: String = "", url: String = "") =
    Skill.newBuilder()
      .setName(name)
      .setBuiltIn(builtIn)
      .setInstructions(instructions)
      .setSkillUrl(url)
      .setImportDirName(if (url.isEmpty()) (if (builtIn) "assets/skills/$name" else "skills/$name") else "")
      .setSelected(true)
      .build()

  /** The tools below must stop before they read or store anything. */
  private val noStorage =
    Proxy.newProxyInstance(javaClass.classLoader, arrayOf(DataStoreRepository::class.java)) { _, method, _ ->
      throw AssertionError("the tool used stored data (${method.name}) without the owner's OK")
    } as DataStoreRepository

  private val calendarSkill =
    skill("read-calendar-events", instructions = "Call `run_intent` with intent `read_calendar_events`.")

  @Test
  fun aCalendarReadIsAskedOnEveryCallAndNotByUpstreamsPrompt() {
    val guard = SensitiveDataGuard()
    val tool = RunIntentTool(ContextWrapper(null), skills(calendarSkill))
    tool.executionContext = context(guard, ownerAllows = false, upstream = SensitiveDataDecision.ALLOW_FOR_CONVERSATION)
    repeat(2) {
      val result = tool.runIntent("read_calendar_events", "{\"date\":\"2026-01-01\"}")
      assertEquals("failed", result["status"])
      assertEquals("The user did not allow this action.", result["error"])
    }
    assertEquals(List(2) { "ours: Allow \"read_calendar_events\"?" }, asked.toList())
    assertFalse("nothing was read", guard.hasSensitiveDataInContext)
  }

  @Test
  fun anAllowedCalendarReadIsRememberedForUpstreamsSharingWarning() {
    val guard = SensitiveDataGuard()
    val tool = RunIntentTool(ContextWrapper(null), skills(calendarSkill))
    tool.executionContext = context(guard, ownerAllows = true)
    // What the stubbed Android classes do after the OK doesn't matter here.
    runCatching { tool.runIntent("read_calendar_events", "not json") }
    assertEquals("ours: Allow \"read_calendar_events\"?", asked.first())
    assertTrue(guard.hasSensitiveDataInContext)
    assertFalse("the owner is not asked twice", asked.any { it.startsWith("upstream") })
  }

  @Test
  fun anIntentNeedsAChannelToAskOnAndAnEnabledBuiltInSkill() {
    val noChannel = RunIntentTool(ContextWrapper(null), skills(calendarSkill))
    noChannel.executionContext = ToolExecutionContext("t", SensitiveDataGuard(), actionChannel = null, turnJob = Job())
    assertEquals("failed", noChannel.runIntent("read_calendar_events", "{}")["status"])

    // Upstream's rule: an imported skill can't unlock an intent, whatever its instructions say.
    val imported =
      skill("read-calendar-events", builtIn = false, instructions = "intent `read_calendar_events`")
    // Ours: the enabled skill's instructions must name the intent.
    val silent = skill("read-calendar-events", instructions = "Nothing to see.")
    for (provider in listOf(skills(), skills(imported), skills(silent))) {
      val tool = RunIntentTool(ContextWrapper(null), provider)
      tool.executionContext = context(ownerAllows = true)
      assertEquals("failed", tool.runIntent("read_calendar_events", "{}")["status"])
    }
    assertEquals("nobody was asked", emptyList<String>(), asked.toList())
  }

  @Test
  fun theReminderThisBuildCannotSetFailsWithoutAskingAnyone() {
    val learn = skill("learn-something-new", instructions = "Call `run_intent` with intent `schedule_notification`.")
    val tool = RunIntentTool(ContextWrapper(null), skills(learn))
    tool.executionContext = context(ownerAllows = true, upstream = SensitiveDataDecision.ALLOW_ONCE)
    val result = tool.runIntent("schedule_notification", "{}")
    assertEquals("failed", result["status"])
    assertEquals("Scheduled notifications are not available in this app.", result["error"])
    assertEquals("nobody was asked", emptyList<String>(), asked.toList())
  }

  @Test
  fun aRefusedIntentIsShownAsFailed() {
    val shown = CopyOnWriteArrayList<String>()
    val tool = RunIntentTool(ContextWrapper(null), skills(calendarSkill))
    tool.executionContext = context(ownerAllows = false).copy(onProgress = { shown += it.toString() })
    tool.runIntent("read_calendar_events", "{}")
    assertEquals(shown.toString(), 1, shown.size)
  }

  @Test
  fun aSkillWithNetworkIsAskedOnEveryCallBeforeUpstreamsPrompt() {
    val imported = skill("mine", builtIn = false)
    val tool = RunJsTool(skills(imported), noStorage, isNetworkAllowed = { true })
    tool.executionContext = context(ownerAllows = false, upstream = SensitiveDataDecision.ALLOW_FOR_CONVERSATION)
    repeat(2) { assertEquals("failed", tool.runJs("mine", "index.html", "{}")["status"]) }
    assertEquals(List(2) { "ours: Run \"mine\" with network access?" }, asked.toList())

    asked.clear()
    tool.executionContext = context(ownerAllows = true, upstream = SensitiveDataDecision.DENY)
    assertEquals("failed", tool.runJs("mine", "index.html", "{}")["status"])
    assertEquals(
      listOf("ours: Run \"mine\" with network access?", "upstream: ${SensitiveDataRequest.RunSkill::class.simpleName}"),
      asked.toList(),
    )
  }

  @Test
  fun aSkillFromTheInternetDoesNotRunWhileItsNetworkSwitchIsOff() {
    val remote = skill("remote", builtIn = false, url = "https://skills.example/remote")
    val tool = RunJsTool(skills(remote), noStorage, isNetworkAllowed = { false })
    tool.executionContext = context(ownerAllows = true, upstream = SensitiveDataDecision.ALLOW_ONCE)
    val result = tool.runJs("remote", "index.html", "{}")
    assertEquals("failed", result["status"])
    assertTrue("${result["error"]}", "${result["error"]}".contains("network access is off"))
    assertEquals("nobody was asked", emptyList<String>(), asked.toList())
  }

  @Test
  fun aScriptNameThatLeavesTheSkillIsRefused() {
    val tool = RunJsTool(skills(skill("mine", builtIn = false)), noStorage, isNetworkAllowed = { true })
    tool.executionContext = context(ownerAllows = true, upstream = SensitiveDataDecision.ALLOW_ONCE)
    for (name in listOf("../other/scripts/index.html", "index.html?x=1", "index.html#x", "%2e%2e/x", "https://evil.example/x")) {
      assertEquals(name, "failed", tool.runJs("mine", name, "{}")["status"])
    }
    assertEquals("nobody was asked", emptyList<String>(), asked.toList())
  }
}
