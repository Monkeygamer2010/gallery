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

package com.google.ai.edge.gallery.phoneagent.downloads

import com.google.ai.edge.gallery.data.ModelStorageMigrator
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Upstream's move of the downloaded models to internal storage happens only where it is meant to. */
class ModelFoldersTest {
  @get:Rule val folder = TemporaryFolder()

  private fun migrate(external: File, internal: File, chosenNow: File) {
    File(external, "Gemma/1").mkdirs()
    File(external, "Gemma/1/model.litertlm").writeText("several GB")
    val migrator =
      ModelStorageMigrator(
        modelsDir = internal,
        legacyDirProvider = { legacyModelsDir(external, chosenNow) },
        ioDispatcherProvider = { Dispatchers.IO },
      )
    runBlocking { migrator.migrateModelDirectories(setOf("Gemma")) }
  }

  @Test
  fun modelsStayWhenInternalStorageOnlyStoodIn() {
    val external = folder.newFolder("external")
    val internal = folder.newFolder("internal")
    // External storage wasn't ready when the app started; now it is, and it is the right one.
    migrate(external, internal, chosenNow = external)
    assertTrue(File(external, "Gemma/1/model.litertlm").isFile)
    assertFalse(File(internal, "Gemma").exists())
  }

  @Test
  fun theAppsMigratorUsesThisRule() {
    val source = File("src/main/java/com/google/ai/edge/gallery/data/ModelStorageMigrator.kt").readText()
    assertTrue("legacyModelsDir(external = context.getExternalFilesDir(null), chosenNow = getModelStorageDir(context))" in source)
  }

  @Test
  fun modelsStillMoveWhereInternalStorageIsChosenOnPurpose() {
    val external = folder.newFolder("external")
    val internal = folder.newFolder("internal")
    migrate(external, internal, chosenNow = internal)
    assertTrue(File(internal, "Gemma/1/model.litertlm").isFile)
  }
}
