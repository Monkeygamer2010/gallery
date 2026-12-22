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

import com.google.ai.edge.gallery.tools.AskInfoToolAction
import com.google.ai.edge.gallery.tools.AskMcpToolCallPermissionAction
import com.google.ai.edge.gallery.tools.AskSensitiveDataPermissionAction
import com.google.ai.edge.gallery.tools.CallJsToolAction
import com.google.ai.edge.gallery.tools.RequestPermissionToolAction
import com.google.ai.edge.gallery.tools.ToolAction
import com.google.ai.edge.gallery.tools.ToolExecutionContext
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.ensureActive

/**
 * Where a chat tool runs: inside its turn. Stop ends the turn's job, and with it a tool that waits
 * for the owner, a web page or a server; without a running turn a tool doesn't start at all.
 */
fun ToolExecutionContext?.inTurn(dispatcher: CoroutineDispatcher): CoroutineContext =
  dispatcher + (this?.turnJob ?: Job().apply { cancel() })

/** The action channel as one turn sees it: when the turn ends, its open questions are withdrawn. */
fun SendChannel<ToolAction>.forTurn(turn: Job): SendChannel<ToolAction> {
  val target = this
  return object : SendChannel<ToolAction> by target {
    override suspend fun send(element: ToolAction) {
      turn.ensureActive()
      turn.invokeOnCompletion { element.answer?.cancel() }
      target.send(element)
    }
  }
}

/** What the tool behind this action waits for. */
val ToolAction.answer: CompletableDeferred<*>?
  get() =
    when (this) {
      is ConfirmToolCallAction -> result
      is AskSensitiveDataPermissionAction -> result
      is AskMcpToolCallPermissionAction -> result
      is RequestPermissionToolAction -> result
      is AskInfoToolAction -> result
      is CallJsToolAction -> result
      else -> null
    }
