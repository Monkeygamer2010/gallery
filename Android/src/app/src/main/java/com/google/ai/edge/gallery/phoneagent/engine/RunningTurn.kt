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

import com.google.ai.edge.litertlm.MessageCallback
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * One turn of a conversation: from sending the message to the engine's last callback, with every
 * tool call in between. The engine drops a cancel that arrives while none of its tasks runs, which
 * since LiteRT-LM 0.21.0 is the whole time a tool runs, so a stop is repeated until the turn ended.
 */
class RunningTurn(private val cancel: () -> Unit) {
  private val ended = CountDownLatch(1)

  /** Called by the engine's last callback of the turn. */
  fun end() = ended.countDown()

  /** Blocks until the turn ended. Returns false if it still runs after [timeoutMs]. */
  fun stopAndWait(timeoutMs: Long = 30_000, everyMs: Long = 100): Boolean {
    val start = System.nanoTime()
    while (ended.count > 0) {
      runCatching(cancel)
      if (ended.await(everyMs, TimeUnit.MILLISECONDS)) return true
      if (System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(timeoutMs)) return false
    }
    return true
  }
}

/** [callback] with the end of the turn reported first, whichever way it ends. */
fun RunningTurn.endWith(callback: MessageCallback): MessageCallback =
  object : MessageCallback by callback {
    override fun onDone() {
      end()
      callback.onDone()
    }

    override fun onError(throwable: Throwable) {
      end()
      callback.onError(throwable)
    }
  }
