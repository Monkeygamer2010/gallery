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

import java.net.URI

/**
 * Checks for the paths and URLs that skills and the model hand to the app. All of them are untrusted:
 * the model picks script names, and a skill's result picks the page shown in chat.
 */
object SkillPaths {
  /** Host that the skill WebViews serve local files from; never resolved on the network. */
  const val LOCAL_HOST = "appassets.androidplatform.net"

  /** The only part of the APK's assets that skill pages may load. */
  private const val BUILT_IN_SKILLS_PREFIX = "/assets/skills/"

  private val UNESCAPED_IN_PATHS = Regex("[\\[\\]|^]")
  private const val MAX_PATH_LENGTH = 256
  private val SEGMENT = Regex("[A-Za-z0-9_][A-Za-z0-9._-]*")

  /**
   * True for a plain relative path such as "index.html" or "lib/chart.js". Rejects empty segments,
   * "." and "..", hidden files, absolute paths, schemes, backslashes, percent escapes and anything
   * outside `[A-Za-z0-9._-]`, so a path can never leave the skill's own folder.
   */
  fun isSafeRelativePath(path: String): Boolean =
    path.length in 1..MAX_PATH_LENGTH && path.split('/').all { SEGMENT.matches(it) }

  /**
   * True for a page inside the skill, optionally with a query or fragment:
   * "dashboard.html?date=2026-01-01". The part before '?' or '#' must pass [isSafeRelativePath].
   */
  fun isSafeRelativeUrl(url: String): Boolean {
    val end = url.indexOfAny(charArrayOf('?', '#')).let { if (it < 0) url.length else it }
    val rest = url.substring(end)
    return isSafeRelativePath(url.substring(0, end)) &&
      rest.length <= 4 * MAX_PATH_LENGTH &&
      rest.none { it.isISOControl() || it.isWhitespace() || it == '\\' }
  }

  /** What the sandbox does with one request of a skill page. */
  enum class RequestKind {
    /** A skill file on the local hosts; the web view client serves it or answers 404. */
    LOCAL,

    /** On a local host, but not a place skills are served from. */
    LOCAL_NOT_SERVED,

    /** An https request of a skill whose "Allow network" switch is on. */
    NETWORK,
    REFUSED,
  }

  /**
   * Sorts a request of a skill page. Local hosts are [LOCAL_HOST] (built-in skills) and its
   * subdomains (imported skills, one each); they never resolve on the network, so anything on them
   * that isn't plain https on the default port gets no answer rather than being passed on. An
   * address that can't be read is never local.
   */
  fun requestKind(url: String, allowNetwork: Boolean): RequestKind {
    // The query isn't needed, and may hold characters java.net.URI refuses ("{", "|"). In a file
    // name the web view leaves a few of them as they are.
    val address = url.substringBefore('#').substringBefore('?')
    val uri = runCatching { URI(UNESCAPED_IN_PATHS.replace(address) { "%%%02X".format(it.value[0].code) }) }.getOrNull()
    val host = uri?.host?.lowercase()
    if (host == LOCAL_HOST || host?.endsWith(".$LOCAL_HOST") == true) {
      val path = uri.path.orEmpty()
      val plainHttps =
        uri.scheme.equals("https", ignoreCase = true) &&
          uri.rawUserInfo == null &&
          (uri.port == -1 || uri.port == 443)
      val served = host != LOCAL_HOST || path.startsWith(BUILT_IN_SKILLS_PREFIX)
      return if (plainHttps && served && path.split('/').none { it == ".." || it == "." }) {
        RequestKind.LOCAL
      } else {
        RequestKind.LOCAL_NOT_SERVED
      }
    }
    return if (allowNetwork && url.startsWith("https://", ignoreCase = true)) RequestKind.NETWORK
    else RequestKind.REFUSED
  }

  /** True for an absolute web address (http or https, in any letter case) instead of a skill file. */
  fun isExternalUrl(url: String): Boolean =
    url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

  /**
   * Folder name for a skill copied into app storage. Display names come from the document
   * provider the owner picked and may contain separators or "..".
   */
  fun safeDirName(name: String): String =
    name.replace(Regex("[^A-Za-z0-9._-]+"), "-").trimStart('.', '-').take(64).ifEmpty { "skill" }

  /**
   * A file name from a document provider that stays inside the folder it is created in: not empty,
   * not "." or "..", and without path separators or NUL.
   */
  fun isSafeFileName(name: String?): Boolean =
    !name.isNullOrEmpty() &&
      name.length <= MAX_PATH_LENGTH &&
      name != "." &&
      name != ".." &&
      name.none { it == '/' || it == '\\' || it == '\u0000' }

  /**
   * Preferences key for a skill's network switch. It covers where the code comes from, so a
   * different skill that later reuses the name does not inherit the switch.
   */
  fun networkKey(name: String, builtIn: Boolean, importDirName: String, skillUrl: String): String =
    listOf(if (builtIn) "builtin" else "custom", name, importDirName, skillUrl).joinToString("\u0000")
}
