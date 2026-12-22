/*
 * Copyright 2026 Google LLC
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

package com.google.ai.edge.gallery.tools

import android.net.Uri
import android.util.Log
import com.google.ai.edge.gallery.common.isLocalAppAssetHost
import com.google.ai.edge.gallery.data.DataStoreRepository
import com.google.ai.edge.gallery.phoneagent.confirm.ConfirmToolCallAction
import com.google.ai.edge.gallery.phoneagent.confirm.ToolCallPolicy
import com.google.ai.edge.gallery.phoneagent.confirm.inTurn
import com.google.ai.edge.gallery.phoneagent.skills.SkillPaths
import com.google.ai.edge.gallery.phoneagent.skills.isRemote
import com.google.ai.edge.gallery.proto.Skill
import com.google.ai.edge.gallery.skills.SkillsProvider
import com.google.ai.edge.gallery.skills.getJsSkillUrl
import com.google.ai.edge.gallery.skills.getJsSkillWebviewUrl
import com.google.ai.edge.gallery.skills.secretKey
import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam
import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.Moshi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

private const val TAG = "AGRunJsTool"

/** A single file name in a skill's scripts folder, e.g. "index.html"; no paths or URL parts. */
private val SAFE_SCRIPT_NAME = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]*")

class RunJsTool(
  private val skillsProvider: SkillsProvider,
  private val dataStoreRepository: DataStoreRepository,
  // PhoneAgent fork: the per-skill "Allow network" switch; off unless the owner turned it on.
  private val isNetworkAllowed: (Skill) -> Boolean = { false },
) : ToolDefinition {
  override val alwaysAllow: Boolean = false
  @Volatile override var executionContext: ToolExecutionContext? = null

  var resultImageToShow: CallJsSkillResultImage? = null
  var resultWebviewToShow: CallJsSkillResultWebview? = null

  /** Call JS skill */
  @Tool(description = "Runs JS script")
  fun runJs(
    @ToolParam(description = "The name of skill") skillName: String,
    @ToolParam(description = "The script name to run. Use 'index.html' if not provided by user")
    scriptName: String,
    @ToolParam(
      description = "The data to pass to the script. Use empty string if not provided by user"
    )
    data: String,
  ): Map<String, Any> {
    val turnExecutionContext = executionContext
    return runBlocking(turnExecutionContext.inTurn(Dispatchers.Default)) { // PhoneAgent fork: ends with the turn
      // PhoneAgent fork: never log the data; it can contain screen contents.
      Log.d(TAG, "runJS tool called")

      val toolCall =
        ToolCallInfo(
          toolName = "run_js",
          args = mapOf("skillName" to skillName, "scriptName" to scriptName),
        )
      val skill = skillsProvider.loadSkill(skillName)

      if (skill == null) {
        turnExecutionContext?.reportProgress(
          ToolProgressEvent.failed(
            progressTitle = ToolProgressTitle.CallSkillFailed(skillName),
            toolCall = toolCall,
          )
        )
        return@runBlocking mapOf("error" to "Skill \"$skillName\" not found", "status" to "failed")
      }

      // PhoneAgent fork: a missing script name means the documented default script.
      val safeScriptName = scriptName.trim().ifEmpty { "index.html" }
      val scriptPath = "${skill.name}/$safeScriptName"
      val scriptProgressTitle = ToolProgressTitle.CallJsScript(scriptPath)

      // The script name is model-controlled. Only accept a plain file name, so that it can neither
      // reach another skill's scripts (e.g. "../") nor smuggle data in a query or fragment.
      // PhoneAgent fork: our own path check applies as well.
      if (!SAFE_SCRIPT_NAME.matches(safeScriptName) || !SkillPaths.isSafeRelativePath(safeScriptName)) {
        Log.w(TAG, "Rejected unsafe script name for skill '${skill.name}'")
        return@runBlocking mapOf(
          "error" to "Invalid script name \"$scriptName\"",
          "status" to "failed",
        )
      }

      // PhoneAgent fork: a skill whose code comes from the internet runs only with its network switch
      // on.
      val allowNetwork = isNetworkAllowed(skill)
      if (skill.isRemote && !allowNetwork) {
        return@runBlocking mapOf(
          "error" to
            "Skill \"${skill.name}\" is loaded from the internet and network access is off for it. " +
              "Tell the user they can turn on \"Allow network\" for this skill in the skill manager.",
          "status" to "failed",
        )
      }

      // Validate and resolve the script URL before asking for consent or reading any skill secret.
      val url =
        skill.getJsSkillUrl(scriptName = safeScriptName)
          ?: run {
            Log.w(
              TAG,
              "Rejected invalid scriptName or unset JS skill URL for skill \"${skill.name}\"",
            )
            turnExecutionContext?.reportProgress(
              ToolProgressEvent.failed(
                progressTitle = scriptProgressTitle,
                progressStepTitle = ToolProgressStepTitle.CallJsScript(scriptPath),
                addItemDescription = "Invalid script path or JS Skill URL not set properly",
                skill = skill,
                toolCall = toolCall,
              )
            )
            return@runBlocking mapOf(
              "error" to "Invalid script path or JS Skill URL not set properly",
              "status" to "failed",
            )
          }

      // PhoneAgent fork: a skill with network access is confirmed on every call until Phase 4.
      // Upstream's consent below is asked as well: it covers third-party and secret-requiring skills
      // and warns when the conversation holds calendar data.
      if (ToolCallPolicy.skillNeedsConfirmation(allowNetwork)) {
        val confirmation =
          ConfirmToolCallAction(
            title = "Run \"${skill.name}\" with network access?",
            details = "Script: $safeScriptName\nData: $data",
          )
        val channel = turnExecutionContext?.actionChannel
        val allowed = channel != null && run {
          channel.send(confirmation)
          confirmation.result.await()
        }
        if (!allowed) {
          return@runBlocking mapOf("error" to "The user did not allow this skill call.", "status" to "failed")
        }
      }

      // Third-party skills and secret-requiring skills always require user consent; once sensitive
      // data may be in the conversation, third-party skills additionally warn about data sharing.
      val runAllowed =
        turnExecutionContext?.requestSkillRun(
          skillName = skill.name,
          isBuiltIn = skill.builtIn,
          requireSecret = skill.requireSecret,
          scriptName = safeScriptName,
          data = data,
        ) ?: false
      if (!runAllowed) {
        Log.w(TAG, "User did not allow skill '${skill.name}' to run")
        turnExecutionContext?.reportProgress(
          ToolProgressEvent.failed(
            progressTitle = ToolProgressTitle.SkillPermissionDenied(skill.name),
            skill = skill,
            toolCall = toolCall,
          )
        )
        return@runBlocking mapOf("error" to "Permission denied by user", "status" to "failed")
      }
      // Check secret. Key secrets by the resolved skill's per-install ID and origin rather than the
      // raw model-provided skillName so look-alike names cannot access another skill's secret.
      var secret = ""
      if (skill.requireSecret) {
        val secretKey = skill.secretKey()
        val savedSecret = dataStoreRepository.readSecret(key = secretKey)
        if (savedSecret == null || savedSecret.isEmpty()) {
          val action =
            AskInfoToolAction(
              dialogTitle = "Enter secret",
              fieldLabel =
                skill.requireSecretDescription.ifEmpty {
                  "The JS script needs a secret (API key / token) to proceed:"
                },
            )
          turnExecutionContext?.actionChannel?.send(action)
          secret = action.result.await()
          if (secret.isNotEmpty()) {
            dataStoreRepository.saveSecret(key = secretKey, value = secret)
            Log.d(TAG, "Got Secret from ask info dialog for skill '${skill.name}'")
          } else {
            Log.d(TAG, "The ask info dialog got cancelled. No secret.")
          }
        } else {
          secret = savedSecret
        }
      }

      Log.d(TAG, "Calling JS script.") // PhoneAgent fork: never log the data

      // Update progress.
      val parsedUri = Uri.parse(url)
      val displayUrl =
        if (parsedUri.scheme == "https" && isLocalAppAssetHost(parsedUri.host)) {
          url.removePrefix("https://${parsedUri.host}")
        } else {
          url
        }
      turnExecutionContext?.reportProgress(
        ToolProgressEvent.inProgress(
          progressTitle = scriptProgressTitle,
          progressStepTitle = ToolProgressStepTitle.CallJsScript(scriptPath),
          addItemDescription = "- URL: $displayUrl\n- Data: $data",
          skill = skill,
          toolCall = toolCall,
        )
      )

      // Actually run it and wait for the result.
      val action =
        CallJsToolAction(
          url = url,
          data = data.trim().ifEmpty { "{}" },
          secret = secret,
          skillName = skill.name,
          allowNetwork = allowNetwork, // PhoneAgent fork
        )
      val result =
        try {
          turnExecutionContext?.actionChannel?.send(action)
          action.result.await()
        } catch (e: CancellationException) {
          turnExecutionContext?.reportProgress(
            ToolProgressEvent.cancelled(
              progressTitle = scriptProgressTitle,
              skill = skill,
              toolCall = toolCall,
            )
          )
          throw e
        } catch (e: Exception) {
          val errorMessage = e.message ?: "Unknown error"
          Log.e(TAG, "Error running JS script \"$scriptPath\"", e)
          turnExecutionContext?.reportProgress(
            ToolProgressEvent.failed(
              progressTitle = scriptProgressTitle,
              progressStepTitle = ToolProgressStepTitle.CallJsScriptFailed(scriptPath),
              addItemDescription = errorMessage,
              skill = skill,
              toolCall = toolCall,
            )
          )
          return@runBlocking mapOf("error" to errorMessage, "status" to "failed")
        }

      // PhoneAgent fork: tell the model (and so the owner) when the network switch got in the way.
      val networkNote =
        if (!allowNetwork && action.blockedRequests > 0) {
          "The skill tried to use the network, which is off for it, so its result may be " +
            "incomplete. The user can turn on \"Allow network\" for skill \"${skill.name}\" in " +
            "the skill manager."
        } else null

      // Try to parse result to CallJsSkillResult.
      val moshi: Moshi = Moshi.Builder().build()
      val jsonAdapter: JsonAdapter<CallJsSkillResult> =
        moshi.adapter(CallJsSkillResult::class.java).failOnUnknown()
      val resultJson = runCatching { jsonAdapter.fromJson(result) }.getOrNull()
      val error = resultJson?.error

      // Error responses take precedence over empty payload fields so {"error": "..."} fails
      // cleanly.
      when {
        error != null -> {
          turnExecutionContext?.reportProgress(
            ToolProgressEvent.failed(
              progressTitle = scriptProgressTitle,
              progressStepTitle = ToolProgressStepTitle.CallJsScriptFailed(scriptPath),
              addItemDescription = error,
              skill = skill,
              toolCall = toolCall,
            )
          )
          withNote(mapOf("error" to error, "status" to "failed"), networkNote)
        }
        // Failed to parse or unstructured payload: treat the raw output as the result string.
        resultJson == null ||
          (resultJson.result == null && resultJson.webview == null && resultJson.image == null) -> {
          turnExecutionContext?.reportProgress(
            ToolProgressEvent.completed(
              progressTitle = scriptProgressTitle,
              skill = skill,
              toolCall = toolCall,
            )
          )
          withNote(mapOf("result" to result, "status" to "succeeded"), networkNote)
        }
        // Non-error cases.
        else -> {
          // Handle image and webview in result.
          val image = resultJson.image
          val webview = resultJson.webview
          if (image != null) {
            Log.d(TAG, "Got an image response.")
            resultImageToShow = image
          }
          var webviewNote: String? = null
          if (webview != null) {
            Log.d(TAG, "Got an webview response.")
            // PhoneAgent fork: a skill page from the internet needs the skill's network switch, and a
            // local page must stay inside the skill's folder.
            val requested = (webview.url ?: "").trim()
            val isExternal = SkillPaths.isExternalUrl(requested)
            if (isExternal && !(allowNetwork && requested.startsWith("https://", ignoreCase = true))) {
              webviewNote =
                "The skill wanted to show a web page from the internet, but network access is off " +
                  "for it. The user can turn on \"Allow network\" for skill \"${skill.name}\" in the " +
                  "skill manager."
            } else if (!isExternal && !SkillPaths.isSafeRelativeUrl(requested)) {
              webviewNote = "The skill returned an invalid page name, so nothing is shown."
            } else {
              val webviewUrl = skill.getJsSkillWebviewUrl(url = requested)
              if (webviewUrl.isNotEmpty()) {
                resultWebviewToShow = webview.copy(url = webviewUrl, allowNetwork = allowNetwork)
              } else {
                Log.w(TAG, "Skipped invalid or empty webview URL from skill \"${skill.name}\"")
              }
            }
          }
          turnExecutionContext?.reportProgress(
            ToolProgressEvent.completed(
              progressTitle = scriptProgressTitle,
              skill = skill,
              toolCall = toolCall,
            )
          )
          withNote(
            mapOf("result" to (resultJson.result ?: ""), "status" to "succeeded"),
            listOfNotNull(networkNote, webviewNote).joinToString(" ").ifEmpty { null },
          )
        }
      }
    }
  }
}

private fun withNote(result: Map<String, Any>, note: String?): Map<String, Any> =
  if (note == null) result else result + ("note" to note)
