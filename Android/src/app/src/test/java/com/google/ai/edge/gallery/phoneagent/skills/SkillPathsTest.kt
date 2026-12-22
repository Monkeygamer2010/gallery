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

import com.google.ai.edge.gallery.common.getImportedSkillHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillPathsTest {
  @Test
  fun scriptNamesStayInsideTheSkill() {
    for (ok in listOf("index.html", "query.html", "lib/chart.min.js", "a_b-c.v2.html")) {
      assertTrue(ok, SkillPaths.isSafeRelativePath(ok))
    }
    for (bad in
      listOf(
        "",
        "..",
        "../index.html",
        "../../other-skill/scripts/index.html",
        "a/../../b",
        "./index.html",
        ".hidden",
        "/etc/hosts",
        "a//b",
        "a\\b",
        "%2e%2e/x",
        "https://evil.example/x.html",
        "index.html?x=1",
        "index.html#top",
        "a b.html",
        "x".repeat(300),
      )) {
      assertFalse(bad, SkillPaths.isSafeRelativePath(bad))
    }
  }

  @Test
  fun webviewPagesMayCarryAQueryButNotLeaveTheSkill() {
    assertTrue(SkillPaths.isSafeRelativeUrl("dashboard.html?date=2026-01-01&days=7"))
    assertTrue(SkillPaths.isSafeRelativeUrl("webview.html?label=Hello%20world#x"))
    assertFalse(SkillPaths.isSafeRelativeUrl("../shared_prefs/x.xml"))
    assertFalse(SkillPaths.isSafeRelativeUrl("//evil.example/x"))
    assertFalse(SkillPaths.isSafeRelativeUrl("javascript:alert(1)"))
    assertFalse(SkillPaths.isSafeRelativeUrl("page.html?x=1\nHost: evil"))
    assertFalse(SkillPaths.isSafeRelativeUrl("?only=query"))
  }

  @Test
  fun dirAndFileNamesFromDocumentProviders() {
    assertEquals("my-skill", SkillPaths.safeDirName("my-skill"))
    assertEquals("skill", SkillPaths.safeDirName(".."))
    assertEquals("skill", SkillPaths.safeDirName("/"))
    assertEquals("etc-passwd", SkillPaths.safeDirName("../etc/passwd"))
    assertFalse(SkillPaths.safeDirName("a/../b").contains('/'))

    assertTrue(SkillPaths.isSafeFileName("My Image (1).png"))
    for (bad in listOf(null, "", ".", "..", "a/b", "..\\x", "a\u0000b")) {
      assertFalse("$bad", SkillPaths.isSafeFileName(bad))
    }
  }

  @Test
  fun networkKeyDependsOnWhereTheCodeComesFrom() {
    val builtIn = SkillPaths.networkKey("query-wikipedia", true, "assets/skills/query-wikipedia", "")
    val imported = SkillPaths.networkKey("query-wikipedia", false, "skills/query-wikipedia", "")
    val remote = SkillPaths.networkKey("query-wikipedia", false, "", "https://example.com/s")
    assertNotEquals(builtIn, imported)
    assertNotEquals(imported, remote)
    assertNotEquals(builtIn, remote)
    assertEquals(imported, SkillPaths.networkKey("query-wikipedia", false, "skills/query-wikipedia", ""))
  }

  /** Upstream 1.0.25 serves every imported skill from its own subdomain. */
  private val importedHost = getImportedSkillHost("skills/mine")

  @Test
  fun skillFilesAreLocalOnBothKindsOfHost() {
    assertTrue(importedHost, importedHost.endsWith(".${SkillPaths.LOCAL_HOST}"))
    assertNotEquals("skills don't share an origin", importedHost, getImportedSkillHost("skills/other"))
    for (network in listOf(false, true)) {
      for (local in
        listOf(
          "https://${SkillPaths.LOCAL_HOST}/assets/skills/qr-code/scripts/index.html",
          "https://${SkillPaths.LOCAL_HOST}:443/assets/skills/a/scripts/index.html?x={1|2}#y",
          "https://$importedHost/scripts/index.html",
          "HTTPS://${importedHost.uppercase()}/scripts/index.html",
        )) {
        assertEquals(local, SkillPaths.RequestKind.LOCAL, SkillPaths.requestKind(local, network))
      }
    }
  }

  @Test
  fun nothingElseOnTheLocalHostsIsServedOrPassedOn() {
    for (network in listOf(false, true)) {
      for (url in
        listOf(
          "https://${SkillPaths.LOCAL_HOST}/assets/phoneagent/model_allowlist_snapshot.json",
          "https://${SkillPaths.LOCAL_HOST}/assets/skills/../phoneagent/x.json",
          "https://${SkillPaths.LOCAL_HOST}/assets/skills/%2e%2e/phoneagent/x.json",
          "https://${SkillPaths.LOCAL_HOST}/",
          "http://$importedHost/scripts/index.html",
          "https://$importedHost:8443/scripts/index.html",
          "https://user@$importedHost/scripts/index.html",
          "https://$importedHost/scripts/../../other/SKILL.md",
          "ftp://${SkillPaths.LOCAL_HOST}/assets/skills/a/index.html",
        )) {
        assertEquals(url, SkillPaths.RequestKind.LOCAL_NOT_SERVED, SkillPaths.requestKind(url, network))
      }
    }
  }

  @Test
  fun otherAddressesNeedTheNetworkSwitchAndHttps() {
    for (url in
      listOf(
        "https://example.com/x.js",
        "https://${SkillPaths.LOCAL_HOST}.evil.example/x",
        "https://evil${SkillPaths.LOCAL_HOST}/x",
        "https://${SkillPaths.LOCAL_HOST}@evil.example/x",
      )) {
      assertEquals(url, SkillPaths.RequestKind.REFUSED, SkillPaths.requestKind(url, false))
      assertEquals(url, SkillPaths.RequestKind.NETWORK, SkillPaths.requestKind(url, true))
    }
    for (url in listOf("http://example.com/x", "file:///data/x", "content://x/y", "ws://example.com", "", "::")) {
      assertEquals(url, SkillPaths.RequestKind.REFUSED, SkillPaths.requestKind(url, true))
    }
  }

  @Test
  fun aWebAddressIsRecognisedInAnyLetterCase() {
    for (url in listOf("https://example.com", "HTTPS://example.com", "hTTp://example.com")) {
      assertTrue(url, SkillPaths.isExternalUrl(url))
    }
    for (url in listOf("page.html", "https.html", "", "//example.com")) {
      assertFalse(url, SkillPaths.isExternalUrl(url))
    }
  }

  /** A web view leaves these characters in a path as they are; they are fine in a file name. */
  @Test
  fun aSkillsOwnFilesMayHaveBracketsBarsAndCaretsInTheirNames() {
    val host = getImportedSkillHost("mine")
    for (name in listOf("photo[1].png", "a|b.js", "x^2.html")) {
      assertEquals(name, SkillPaths.RequestKind.LOCAL, SkillPaths.requestKind("https://$host/skills/mine/assets/$name", false))
      assertEquals(name, SkillPaths.RequestKind.LOCAL_NOT_SERVED, SkillPaths.requestKind("https://$host/skills/mine/../$name", true))
      assertEquals(name, SkillPaths.RequestKind.REFUSED, SkillPaths.requestKind("https://example.com/$name", false))
      assertEquals(name, SkillPaths.RequestKind.REFUSED, SkillPaths.requestKind("https://$name/skills/mine/x", false))
    }
  }
}
