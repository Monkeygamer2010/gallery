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

import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stop must end a turn also when the engine drops the first cancel, as it does while a tool runs. */
class RunningTurnTest {
  @Test
  fun aStopThatIsLostWhileAToolRunsIsRepeated() {
    val cancels = AtomicInteger()
    lateinit var turn: RunningTurn
    // Like LiteRT-LM 0.21.0: nothing to cancel until the tool has returned and the model goes on.
    turn = RunningTurn { if (cancels.incrementAndGet() == 4) turn.end() }
    assertTrue(turn.stopAndWait(timeoutMs = 10_000, everyMs = 5))
    assertEquals("one cancel would have been lost", 4, cancels.get())
  }

  @Test
  fun aTurnThatEndedIsNotCancelled() {
    val cancels = AtomicInteger()
    val turn = RunningTurn { cancels.incrementAndGet() }
    turn.end()
    assertTrue(turn.stopAndWait())
    assertEquals("a late cancel could hit the next turn", 0, cancels.get())
  }

  @Test
  fun waitingEndsEvenIfTheEngineNeverAnswers() {
    val cancels = AtomicInteger()
    val turn = RunningTurn { cancels.incrementAndGet() }
    assertFalse(turn.stopAndWait(timeoutMs = 60, everyMs = 10))
    val after = cancels.get()
    assertTrue("$after", after >= 2)
    Thread.sleep(50)
    assertEquals("no cancel after giving up", after, cancels.get())
  }

  @Test
  fun aCancelThatFailsIsTriedAgain() {
    val cancels = AtomicInteger()
    lateinit var turn: RunningTurn
    turn = RunningTurn {
      if (cancels.incrementAndGet() < 3) error("Conversation is not alive.")
      turn.end()
    }
    assertTrue(turn.stopAndWait(timeoutMs = 10_000, everyMs = 5))
  }
}
