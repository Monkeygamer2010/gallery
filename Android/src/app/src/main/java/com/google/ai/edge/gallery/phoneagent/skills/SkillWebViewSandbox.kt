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

package com.google.ai.edge.gallery.phoneagent.skills

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.webkit.ServiceWorkerControllerCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * Content-Security-Policy added to every local skill file while the skill has no network access.
 * It refuses what [SkillWebViewSandbox.intercept] cannot see or refuse: WebSocket (`ws:`/`wss:`),
 * plain `http:` and form posts away from the page. `https:` loads are let through to the request
 * hook on purpose, which refuses and counts them, so the model can be told the skill tried to go
 * online.
 */
const val OFFLINE_SKILL_CSP =
  "default-src 'self' 'unsafe-inline' 'unsafe-eval' data: blob: https:; form-action 'self'; base-uri 'self'"

/** WebRTC can open UDP connections that no request hook sees; no skill needs it. */
private const val REMOVE_WEBRTC_SCRIPT =
  """(() => {
  for (const name of ['RTCPeerConnection', 'webkitRTCPeerConnection']) {
    try { Object.defineProperty(window, name, { value: undefined, writable: false, configurable: false }); } catch (e) {}
  }
})();"""

/**
 * Sandbox for the WebViews that run skills (docs/NETWORK.md, "Skills").
 * - Local pages: the web view client serves them (upstream 1.0.25: built-in skills from the APK's
 *   assets on [SkillPaths.LOCAL_HOST], each imported skill from its own folder on its own subdomain,
 *   so skills can't read each other's storage). The sandbox narrows built-in files to assets/skills
 *   and adds [OFFLINE_SKILL_CSP]. Anything else on the local hosts is a 404.
 * - Without [allowNetwork], every other request is refused and counted, top-level navigation away
 *   is cancelled, and local pages carry [OFFLINE_SKILL_CSP].
 * - Always: no file:// or content:// access, no WebRTC, no service-worker network loads.
 */
class SkillWebViewSandbox {
  /** The per-skill "Allow network" switch for the page currently loaded. */
  @Volatile var allowNetwork: Boolean = false

  private val blockedCount = AtomicInteger(0)

  /** Number of requests refused since the last [resetBlockedCount]. */
  val blockedRequests: Int
    get() = blockedCount.get()

  fun resetBlockedCount() {
    blockedCount.set(0)
  }

  /**
   * For [android.webkit.WebViewClient.shouldInterceptRequest]. [serveLocal] is asked only for the
   * local hosts and returns the skill file, or null (or its own 404) when there is none.
   */
  fun intercept(
    request: WebResourceRequest?,
    serveLocal: () -> WebResourceResponse?,
  ): WebResourceResponse? {
    val url = request?.url?.toString() ?: return refused()
    return when (SkillPaths.requestKind(url, allowNetwork)) {
      SkillPaths.RequestKind.LOCAL -> {
        val response = serveLocal() ?: return emptyResponse(404, "Not Found")
        if (!allowNetwork) {
          response.responseHeaders =
            HashMap(response.responseHeaders ?: emptyMap()).apply {
              put("Content-Security-Policy", OFFLINE_SKILL_CSP)
            }
        }
        response
      }
      SkillPaths.RequestKind.LOCAL_NOT_SERVED -> emptyResponse(404, "Not Found")
      SkillPaths.RequestKind.NETWORK -> null
      SkillPaths.RequestKind.REFUSED -> refused()
    }
  }

  /** For [android.webkit.WebViewClient.shouldOverrideUrlLoading]: true cancels the navigation. */
  fun shouldCancelNavigation(url: Uri?): Boolean {
    val kind = url?.let { SkillPaths.requestKind(it.toString(), allowNetwork) } ?: return true
    if (kind == SkillPaths.RequestKind.LOCAL || kind == SkillPaths.RequestKind.NETWORK) return false
    blockedCount.incrementAndGet()
    return true
  }

  /** Applies the settings for the current [allowNetwork] value. Call on the UI thread. */
  fun applyTo(webView: WebView) {
    webView.settings.apply {
      allowFileAccess = false
      allowContentAccess = false
      blockNetworkLoads = !allowNetwork
      setGeolocationEnabled(false)
    }
  }

  private fun refused(): WebResourceResponse {
    blockedCount.incrementAndGet()
    return emptyResponse(403, "Blocked")
  }

  companion object {
    @Volatile private var serviceWorkersLocked = false

    /**
     * One-time setup for a new skill WebView: removes WebRTC from every frame and stops service
     * workers (which bypass the request hook) from loading anything over the network.
     */
    fun install(webView: WebView) {
      if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
        WebViewCompat.addDocumentStartJavaScript(webView, REMOVE_WEBRTC_SCRIPT, setOf("*"))
      }
      if (!serviceWorkersLocked) {
        serviceWorkersLocked = true
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE)) {
          val settings = ServiceWorkerControllerCompat.getInstance().serviceWorkerWebSettings
          if (WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BLOCK_NETWORK_LOADS)) {
            settings.blockNetworkLoads = true
          }
          if (WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_FILE_ACCESS)) {
            settings.allowFileAccess = false
          }
          if (WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_CONTENT_ACCESS)) {
            settings.allowContentAccess = false
          }
        }
      }
    }

    fun emptyResponse(status: Int, reason: String): WebResourceResponse =
      WebResourceResponse(
        "text/plain",
        "UTF-8",
        status,
        reason,
        emptyMap(),
        ByteArrayInputStream(ByteArray(0)),
      )
  }
}
