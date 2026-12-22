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

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine

/** One loaded engine and its current conversation, as [EngineGuard] uses them. Tests pass a fake. */
internal interface NativeEngine<C : Any> {
  /** The lock LlmChatModelHelper takes too: AI Chat can use the same engine. */
  val lock: Any

  /** Only reliable while [lock] is held. */
  val isOpen: Boolean

  var conversation: C?

  fun cancel(conversation: C)

  /** Frees [conversation]; waits for a reply in progress and its last callback. */
  fun close(conversation: C)

  fun closeEngine()
}

/**
 * LiteRT-LM's Kotlin classes check a flag and then use a raw pointer, so one thread can use what
 * another is freeing. Every call that makes, starts, cancels or frees something holds the lock.
 * Closing can wait for a prefill to end: not for the main thread while a run is active.
 */
internal class EngineGuard<C : Any>(private val native: NativeEngine<C>) {
  /** Closes the current conversation and puts [create]'s in its place. */
  fun replace(create: () -> C): C =
    synchronized(native.lock) {
      if (!native.isOpen) throw AgentError(TAKEN)
      closeConversation()
      create().also { native.conversation = it }
    }

  /** [replace], unless another task has put its own conversation in place of [conversation]. */
  fun replaceIfCurrent(conversation: C, create: () -> C) {
    synchronized(native.lock) { if (native.conversation === conversation) replace(create) }
  }

  /**
   * Runs one reply; [send] starts it. Stop and timeouts cancel the coroutine without waiting for
   * the lock; the coroutine then cancels the engine's work itself, before anything else runs.
   */
  suspend fun <T> reply(conversation: C, send: (CancellableContinuation<T>) -> Unit): T =
    try {
      suspendCancellableCoroutine<T> { cont ->
        synchronized(native.lock) {
          if (!native.isOpen || native.conversation !== conversation) throw AgentError(TAKEN)
          // Stopped while the conversation was made: don't start the reply at all.
          if (cont.isActive) send(cont)
        }
      }
    } catch (e: CancellationException) {
      synchronized(native.lock) {
        if (native.conversation === conversation) runCatching { native.cancel(conversation) }
      }
      throw e
    }

  /** Closes the conversation and the engine; does nothing to an engine that is closed already. */
  fun close() {
    synchronized(native.lock) {
      closeConversation()
      if (native.isOpen) runCatching { native.closeEngine() }
    }
  }

  private fun closeConversation() {
    val old = native.conversation ?: return
    native.conversation = null
    // Cancel first: close waits for a reply in progress.
    runCatching { native.cancel(old) }
    runCatching { native.close(old) }
  }

  companion object {
    const val TAKEN = "the model was unloaded or used by another task."
  }
}
