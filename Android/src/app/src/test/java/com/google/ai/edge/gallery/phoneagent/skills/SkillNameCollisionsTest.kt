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

import com.google.ai.edge.gallery.proto.Skill
import com.google.ai.edge.gallery.skills.canonicalId
import com.google.ai.edge.gallery.skills.secretKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillNameCollisionsTest {
  private var ids = 0

  private fun builtIn(name: String) =
    Skill.newBuilder().setName(name).setBuiltIn(true).setImportDirName("assets/skills/$name").setSelected(true).build()

  private fun custom(name: String, dir: String = "skills/$name", url: String = "", installId: String = "") =
    Skill.newBuilder()
      .setName(name)
      .setInstructions("instructions of $name")
      .setImportDirName(if (url.isEmpty()) dir else "")
      .setSkillUrl(url)
      .setInstallId(installId)
      .setRequireSecret(true)
      .setSelected(true)
      .build()

  private fun resolve(builtIns: List<Skill>, customs: List<Skill>, storedBuiltIns: Set<String>? = null) =
    SkillNameCollisions.resolve(builtIns, storedBuiltIns ?: builtIns.mapTo(mutableSetOf()) { it.name }, customs) {
        "id-${++ids}"
      }
      .also { result ->
        // Whatever comes in: every skill is still there, and no two share a canonical name.
        assertEquals(customs.map { it.importDirName to it.skillUrl }, result.customSkills.map { it.importDirName to it.skillUrl })
        val canonical = (builtIns + result.customSkills).map { it.canonicalId() }
        assertFalse(canonical.toString(), canonical.any { it.isEmpty() })
        assertEquals(canonical.toString(), canonical.size, canonical.toSet().size)
      }

  private fun names(builtIns: List<Skill>, customs: List<Skill>) = resolve(builtIns, customs).customSkills.map { it.name }

  @Test
  fun skillsWithoutACollisionAreNotTouched() {
    val customs = listOf(custom("one"), custom("Two Words"))
    val result = resolve(listOf(builtIn("qr-code")), customs)
    assertEquals(customs, result.customSkills)
    assertTrue(result.renamed.isEmpty())
  }

  @Test
  fun aLookAlikeOfABuiltInSkillKeepsEverythingButItsNameAndItsSwitch() {
    val mine = custom("Interactive Map")
    val renamed = resolve(listOf(builtIn("interactive-map")), listOf(mine)).renamed.single()
    assertEquals("Interactive Map-2", renamed.skill.name)
    assertFalse("off, so it can't stand in for the built-in one", renamed.skill.selected)
    assertEquals(
      mine.toBuilder().setName("Interactive Map-2").setSelected(false).setInstallId(renamed.skill.installId).build(),
      renamed.skill,
    )
  }

  @Test
  fun lookAlikesAreFoundByCaseSeparatorsAndUnicode() {
    for (name in listOf("QR-Code", "qr_code", "qr code", "qr\u2013code", "qr-\u200Bcode", "\uFF51\uFF52-code", "qr-code")) {
      assertEquals(listOf("$name-2"), names(listOf(builtIn("qr-code")), listOf(custom(name))))
    }
  }

  @Test
  fun theOldestCustomSkillKeepsItsName() {
    // Skills are stored newest first.
    assertEquals(listOf("my_notes-2", "My Notes"), names(emptyList(), listOf(custom("my_notes"), custom("My Notes"))))
  }

  @Test
  fun aFreeNameIsNeverTakenFromAnotherSkill() {
    assertEquals(
      listOf("Foo-4", "foo-2", "FOO-3", "foo"),
      names(emptyList(), listOf(custom("Foo"), custom("foo-2"), custom("FOO"), custom("foo"))),
    )
  }

  @Test
  fun namesThatNormalizeToNothingGetOne() {
    assertEquals(
      listOf("custom-skill-3", "custom-skill-2", "custom_skill"),
      names(emptyList(), listOf(custom("-", dir = "skills/a"), custom("_", dir = "skills/b"), custom("custom_skill"))),
    )
  }

  @Test
  fun aSecondRunChangesNothing() {
    val builtIns = listOf(builtIn("qr-code"))
    val first = resolve(builtIns, listOf(custom("QR Code"), custom("Foo"), custom("foo"))).customSkills
    val second = resolve(builtIns, first)
    assertEquals(first, second.customSkills)
    assertTrue(second.renamed.isEmpty())
  }

  @Test
  fun anInstalledSkillKeepsItsIdAndSoItsSecret() {
    // A later app update adds a built-in skill with the name of a custom one.
    val mine = custom("weather", installId = "mine")
    val renamed = resolve(listOf(builtIn("weather")), listOf(mine), storedBuiltIns = emptySet()).renamed.single()
    assertEquals(mine.secretKey(), renamed.skill.secretKey())
    assertFalse("nothing to move", renamed.ownsLegacySecret)
  }

  @Test
  fun anOldSecretGoesOnlyToTheSkillItWasSavedFor() {
    val lookAlike = custom("Weather")
    assertTrue(resolve(listOf(builtIn("weather")), listOf(lookAlike)).renamed.single().ownsLegacySecret)
    val sameName = custom("weather")
    assertTrue(
      "the built-in one is new in this build",
      resolve(listOf(builtIn("weather")), listOf(sameName), storedBuiltIns = emptySet()).renamed.single().ownsLegacySecret,
    )
    assertFalse(
      "it could be the built-in one's",
      resolve(listOf(builtIn("weather")), listOf(sameName)).renamed.single().ownsLegacySecret,
    )
    val twice = resolve(emptyList(), listOf(custom("a", dir = "skills/1"), custom("a", dir = "skills/2")))
    assertFalse("two skills with exactly this name", twice.renamed.single().ownsLegacySecret)
  }

  @Test
  fun aRenamedSkillDoesNotInheritANetworkSwitch() {
    val mine = custom("Weather", url = "https://example.com/weather")
    val renamed = resolve(listOf(builtIn("weather")), listOf(mine)).renamed.single().skill
    assertEquals(mine.skillUrl, renamed.skillUrl)
    fun key(s: Skill) = SkillPaths.networkKey(s.name, s.builtIn, s.importDirName, s.skillUrl)
    assertNotEquals(key(mine), key(renamed))
  }
}
