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
import com.google.ai.edge.gallery.skills.SkillIdentity
import com.google.ai.edge.gallery.skills.canonicalId

/**
 * No two skills may share a canonical name; upstream deletes a stored custom skill that breaks this,
 * its files included. Our 1.0.23 allowed look-alike names, and an update can add a built-in skill
 * with a custom skill's name. Such a skill is kept here under a free name, switched off.
 */
object SkillNameCollisions {
  private const val NAMELESS = "custom-skill"

  /** [ownsLegacySecret]: the secret 1.0.23 saved under [original]'s name belongs to this skill alone. */
  data class Renamed(val original: Skill, val skill: Skill, val ownsLegacySecret: Boolean)

  /** [customSkills]: every stored custom skill, in stored order, each with a unique canonical name. */
  data class Result(val customSkills: List<Skill>, val renamed: List<Renamed>)

  fun resolve(
    builtInSkills: List<Skill>,
    storedBuiltInNames: Set<String>,
    storedCustomSkills: List<Skill>,
    newInstallId: () -> String,
  ): Result {
    val taken = builtInSkills.mapTo(mutableSetOf()) { it.canonicalId() }
    // New skills are stored first, so going backwards the oldest one keeps its name. All names that
    // stay are known before a free one is picked, so "x-2" is never taken from a skill that has it.
    val colliding =
      storedCustomSkills.indices.reversed().filterNot { i ->
        val id = storedCustomSkills[i].canonicalId()
        id.isNotEmpty() && taken.add(id)
      }
    val customSkills = storedCustomSkills.toMutableList()
    val renamed =
      colliding.map { i ->
        val original = storedCustomSkills[i]
        val skill =
          original
            .toBuilder()
            .setName(freeName(original.name, taken))
            .setInstallId(original.installId.ifEmpty { newInstallId() })
            .setSelected(false)
            .build()
        customSkills[i] = skill
        Renamed(
          original = original,
          skill = skill,
          ownsLegacySecret =
            original.installId.isEmpty() &&
              original.name !in storedBuiltInNames &&
              storedCustomSkills.count { it.name == original.name } == 1,
        )
      }
    return Result(customSkills, renamed)
  }

  private fun freeName(name: String, taken: MutableSet<String>): String {
    val nameless = SkillIdentity.canonicalName(name).isEmpty()
    val base = if (nameless) NAMELESS else name
    val numbered = generateSequence(2) { it + 1 }.map { "$base-$it" }
    val candidates = if (nameless) sequenceOf(base) + numbered else numbered
    return candidates.first { taken.add(SkillIdentity.canonicalName(it)) }
  }
}
