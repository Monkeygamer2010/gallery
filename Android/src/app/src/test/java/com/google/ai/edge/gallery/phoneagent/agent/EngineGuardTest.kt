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

package com.google.ai.edge.gallery.phoneagent.agent

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeConversation(val id: Int) {
  val alive = AtomicBoolean(true)
  @Volatile var freed = false
}

/** Frees like LiteRT-LM 0.21.0 and records in [crashes] what would touch freed memory there. */
private class FakeEngine : NativeEngine<FakeConversation> {
  override val lock = Any()
  @Volatile override var isOpen = true
  @Volatile override var conversation: FakeConversation? = null
  val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
  val crashes: MutableList<String> = Collections.synchronizedList(mutableListOf())
  val closeStarted = CountDownLatch(1)
  /** A close waits for this, as the native destructor waits for a reply in progress. */
  @Volatile var replyEnds = CountDownLatch(0)
  private val ids = AtomicInteger()
  private val freeing = AtomicInteger()

  fun create(): FakeConversation {
    check(isOpen) { "Engine is not initialized." }
    return FakeConversation(ids.incrementAndGet()).also { calls += "create ${it.id}" }
  }

  fun send(conversation: FakeConversation) = use("send", conversation)

  override fun cancel(conversation: FakeConversation) = use("cancel", conversation)

  override fun close(conversation: FakeConversation) {
    check(conversation.alive.compareAndSet(true, false)) { "Conversation is closed already." }
    freeing.incrementAndGet()
    closeStarted.countDown()
    replyEnds.await(10, TimeUnit.SECONDS)
    conversation.freed = true
    freeing.decrementAndGet()
    calls += "close ${conversation.id}"
  }

  override fun closeEngine() {
    check(isOpen) { "Engine is not initialized." }
    if (freeing.get() > 0) crashes += "engine freed while a conversation was being freed"
    isOpen = false
    calls += "close engine"
  }

  private fun use(what: String, conversation: FakeConversation) {
    check(conversation.alive.get()) { "Conversation is not alive." }
    if (conversation.freed || !isOpen) crashes += "$what ${conversation.id} after it was freed"
    calls += "$what ${conversation.id}"
  }
}

/** The calls AgentEngine made before EngineGuard: the same steps, no lock. */
private class WithoutGuard(private val native: FakeEngine) {
  fun endRun() {
    runCatching { native.conversation?.let { native.close(it) } }
    runCatching { native.conversation = native.create() }
  }

  fun close() {
    runCatching { native.conversation?.let { native.cancel(it) } }
    runCatching { native.conversation?.let { native.close(it) } }
    runCatching { native.closeEngine() }
  }
}

class EngineGuardTest {
  private val native = FakeEngine()
  private val guard = EngineGuard(native)

  /** Stop during a reply: the run's end closes the conversation while the model is unloaded. */
  private fun stopThenUnload(endRun: () -> Unit, unload: () -> Unit) {
    native.replyEnds = CountDownLatch(1)
    val run = thread { endRun() }
    assertTrue(native.closeStarted.await(5, TimeUnit.SECONDS))
    val other = thread { unload() }
    // Without a lock the unload finishes now; with it, it waits for the run's end.
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (other.isAlive && other.state != Thread.State.BLOCKED && System.nanoTime() < deadline) Thread.sleep(1)
    native.replyEnds.countDown()
    run.join(5_000)
    other.join(5_000)
    assertFalse("deadlock", run.isAlive || other.isAlive)
  }

  @Test
  fun theEngineIsNeverFreedWhileAConversationIsBeingFreed() {
    val first = guard.replace { native.create() }
    stopThenUnload({ guard.replaceIfCurrent(first) { native.create() } }, { guard.close() })
    assertEquals(emptyList<String>(), native.crashes.toList())
    assertEquals("close engine", native.calls.last())
  }

  // The same scenario with the old call order: proves the test above fails without the guard.
  @Test
  fun theOldOrderFreesTheEngineTooEarly() {
    native.conversation = native.create()
    val old = WithoutGuard(native)
    stopThenUnload({ old.endRun() }, { old.close() })
    assertEquals(listOf("engine freed while a conversation was being freed"), native.crashes.toList())
  }

  @Test
  fun aStepWhoseModelWasUnloadedEndsWithAnErrorInsteadOfSending() {
    val conversation = guard.replace { native.create() }
    guard.close()
    assertThrows(AgentError::class.java) {
      runBlocking { guard.reply<Unit>(conversation) { native.send(conversation) } }
    }
    assertThrows(AgentError::class.java) { guard.replace { native.create() } }
    assertFalse("send 1" in native.calls)
    assertEquals(emptyList<String>(), native.crashes.toList())
  }

  @Test
  fun stopBeforeTheReplyStartsIsNotLost() = runBlocking<Unit> {
    val conversation = guard.replace { native.create() }
    val job = launch {
      cancel() // Stop, while the conversation was being made.
      guard.reply<Unit>(conversation) { native.send(conversation) }
    }
    job.join()
    assertFalse("send 1" in native.calls)
  }

  @Test
  fun stopCancelsTheReplyBeforeTheRunsEndReplacesTheConversation() = runBlocking<Unit> {
    val conversation = guard.replace { native.create() }
    val sent = CountDownLatch(1)
    val job =
      launch(Dispatchers.IO) {
        try {
          guard.reply<Unit>(conversation) {
            native.send(conversation)
            sent.countDown()
          }
        } finally {
          guard.replaceIfCurrent(conversation) { native.create() }
        }
      }
    assertTrue(sent.await(5, TimeUnit.SECONDS))
    job.cancelAndJoin()
    assertEquals(listOf("create 1", "send 1", "cancel 1", "cancel 1", "close 1", "create 2"), native.calls.toList())
    assertEquals(emptyList<String>(), native.crashes.toList())
  }

  @Test
  fun stopNeverWaitsForTheLock() {
    val conversation = guard.replace { native.create() }
    val sent = CountDownLatch(1)
    val job =
      CoroutineScope(Dispatchers.IO).launch {
        guard.reply<Unit>(conversation) {
          native.send(conversation)
          sent.countDown()
        }
      }
    assertTrue(sent.await(5, TimeUnit.SECONDS))
    val held = CountDownLatch(1)
    val release = CountDownLatch(1)
    val holder = thread { synchronized(native.lock) { held.countDown(); release.await(10, TimeUnit.SECONDS) } }
    assertTrue(held.await(5, TimeUnit.SECONDS))
    val stop = thread { job.cancel() }
    stop.join(2_000)
    val waited = stop.isAlive
    release.countDown()
    holder.join(5_000)
    assertFalse("Stop waited for the lock", waited)
    runBlocking { job.join() }
    assertTrue("cancel 1" in native.calls)
  }

  @Test
  fun theRunsEndLeavesAnotherTasksConversationAlone() {
    val conversation = guard.replace { native.create() }
    native.conversation = native.create() // AI Chat took the engine over.
    guard.replaceIfCurrent(conversation) { native.create() }
    assertEquals(2, native.conversation?.id)
  }

  @Test
  fun closingAnEngineAnotherTaskClosedDoesNothing() {
    guard.replace { native.create() }
    native.closeEngine()
    guard.close()
    assertEquals(1, native.calls.count { it == "close engine" })
  }
}
