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

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.google.ai.edge.gallery.data.DataStoreRepository
import com.google.ai.edge.gallery.proto.Skill
import com.google.ai.edge.gallery.skills.SkillManager
import com.google.ai.edge.gallery.skills.secretKey
import java.io.File
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The first start after an update from 1.0.23: upstream's SkillManager moves every custom skill to
 * its new form. No skill, file or secret of the owner may get lost, also when it is interrupted.
 */
class SkillMigrationTest {
  @get:Rule val folder = TemporaryFolder()

  private class Killed : IOException("the process ends here")

  /** What is on disk: it outlives a "process". Only writes count down to the kill. */
  private class Disk(var skills: List<Skill>, val secrets: MutableMap<String, String>) {
    var writesLeft = Int.MAX_VALUE

    private fun write(change: () -> Unit) {
      if (writesLeft-- <= 0) throw Killed()
      change()
    }

    val repository =
      Proxy.newProxyInstance(javaClass.classLoader, arrayOf(DataStoreRepository::class.java)) { _, method, args ->
        when (method.name) {
          "getAllSkills" -> skills
          "setSkills" -> write { @Suppress("UNCHECKED_CAST") (args[0] as List<Skill>).let { skills = it.toList() } }
          "addSkill" -> write { skills = listOf(args[0] as Skill) + skills }
          "readSecret" -> secrets[args[0]]
          "saveSecret" -> write { secrets[args[0] as String] = args[1] as String }
          "deleteSecret" -> write { secrets.remove(args[0]) }
          else -> throw AssertionError("not expected here: ${method.name}")
        }
      } as DataStoreRepository
  }

  private val allowed = mutableMapOf<String, Boolean>()

  private val context =
    object : ContextWrapper(null) {
      override fun getApplicationContext(): Context = this

      override fun getFilesDir(): File = folder.root

      override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = prefs
    }

  private val prefs: SharedPreferences = proxy { method, args ->
    when (method) {
      "getBoolean" -> allowed[args[0]] ?: args[1]
      "edit" -> editor
      else -> throw AssertionError(method)
    }
  }

  private val editor: SharedPreferences.Editor by lazy {
    proxy { method, args ->
      when (method) {
        "remove" -> editor.also { allowed.remove(args[0]) }
        "apply" -> null
        else -> throw AssertionError(method)
      }
    }
  }

  private inline fun <reified T : Any> proxy(crossinline answer: (String, Array<out Any?>) -> Any?): T =
    Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
      answer(method.name, args ?: emptyArray())
    } as T

  /** A custom skill as 1.0.23 stored it: no install id, its secret under its name, files on disk. */
  private fun stored(name: String, dir: String): Skill {
    File(folder.root, "skills/$dir/scripts").mkdirs()
    File(folder.root, "skills/$dir/scripts/index.html").writeText("page of $name")
    return Skill.newBuilder().setName(name).setImportDirName("skills/$dir").setRequireSecret(true).setSelected(true).build()
  }

  private fun disk() =
    Disk(
      skills = listOf(stored("My Notes", "a"), stored("my-notes", "b"), stored("weather", "c")),
      secrets = mutableMapOf("skill___My Notes" to "secret a", "skill___my-notes" to "secret b", "skill___weather" to "secret c"),
    )

  private fun load(disk: Disk) = runBlocking { SkillManager(disk.repository, context) { null }.loadSkills(emptySet()) }

  private fun assertNothingLost(disk: Disk) {
    assertEquals(listOf("skills/a", "skills/b", "skills/c"), disk.skills.map { it.importDirName })
    assertEquals(listOf("My Notes-2", "my-notes", "weather"), disk.skills.map { it.name })
    assertEquals(listOf(false, true, true), disk.skills.map { it.selected })
    assertEquals(listOf("secret a", "secret b", "secret c"), disk.skills.map { disk.secrets[it.secretKey()] })
    for (dir in listOf("a", "b", "c")) assertTrue(File(folder.root, "skills/$dir/scripts/index.html").isFile)
  }

  @Test
  fun lookAlikeSkillsKeepTheirFilesAndSecrets() {
    val disk = disk()
    load(disk)
    assertNothingLost(disk)
    assertEquals("the old keys are cleaned up", emptyList<String>(), disk.secrets.keys.filter { it.startsWith("skill___") })
  }

  @Test
  fun aRenamedSkillLosesItsNetworkSwitchAndTheOthersKeepTheirs() {
    val disk = disk()
    val (first, second) = disk.skills
    for (skill in listOf(first, second)) allowed[networkKey(skill)] = true
    load(disk)
    assertEquals(mapOf(networkKey(second) to true), allowed)
  }

  private fun networkKey(skill: Skill) = SkillPaths.networkKey(skill.name, skill.builtIn, skill.importDirName, skill.skillUrl)

  /** The chat opens without skills when their secrets can't be read; one can be added even then. */
  @Test
  fun aSkillAddedBeforeTheMigrationLeavesTheOldSecretsAlone() {
    val disk = disk()
    runBlocking { SkillManager(disk.repository, context) { null }.saveSkillEdit(-1, "weather", "d", "i", emptyMap()) }
    load(disk) // the next start
    val (added, stored) = disk.skills.filter { "weather" in it.name }
    assertEquals(listOf("weather-2", "weather"), listOf(added.name, stored.name))
    assertEquals("skills/c", stored.importDirName)
    assertEquals(listOf(null, "secret c"), listOf(disk.secrets[added.secretKey()], disk.secrets[stored.secretKey()]))
  }

  @Test
  fun anInterruptedMigrationLosesNothing() {
    var kills = 0
    for (writes in 0..100) {
      val disk = disk().apply { writesLeft = writes }
      val finished =
        try {
          load(disk)
          true
        } catch (e: Exception) {
          val cause = generateSequence<Throwable>(e) { (it as? InvocationTargetException)?.targetException ?: it.cause }
          assertTrue(e.toString(), cause.any { it is Killed })
          false
        }
      disk.writesLeft = Int.MAX_VALUE
      load(disk) // the next start
      assertNothingLost(disk)
      if (finished) break
      kills++
    }
    assertTrue("$kills points tried", kills >= 7)
  }
}
