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

package com.google.ai.edge.gallery.phoneagent.os

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Any app can start the launcher activity; only our own links may decide what it opens. */
class InternalLinksTest {
  private val mainActivity = "com.google.ai.edge.gallery.MainActivity"
  private val modelLink = "com.google.ai.edge.gallery://model/llm_chat/Gemma-4-E2B-it"

  @Test
  fun aLinkSentToTheAliasIsKept() {
    for (link in listOf(modelLink, "com.google.ai.edge.gallery://global_model_manager")) {
      assertEquals(link, linkToKeep(INTERNAL_LINKS_ALIAS, link))
    }
    assertNull(linkToKeep(INTERNAL_LINKS_ALIAS, null))
  }

  @Test
  fun aLinkSentToAnythingElseIsDropped() {
    val others = listOf(mainActivity, null, "", INTERNAL_LINKS_ALIAS + "2", "x.$INTERNAL_LINKS_ALIAS")
    for (component in others) assertNull("$component", linkToKeep(component, modelLink))
    assertNull(linkToKeep(mainActivity, "android-app://androidx.navigation/homepage"))
  }

  /** Android's Intent is a stub in JVM tests, so this checks where the cleaning is called. */
  @Test
  fun mainActivityCleansEveryIntentBeforeAnythingReadsIt() {
    val source = File("src/main/java/com/google/ai/edge/gallery/MainActivity.kt").readText()
    val onCreate = source.substringAfter("override fun onCreate(").substringBefore("override fun onNewIntent(")
    assertTrue(onCreate.indexOf("intent = intent.withOnlyInternalLink()") in 0 until onCreate.indexOf("super.onCreate("))
    val onNewIntent =
      source.substringAfter("override fun onNewIntent(").substringBefore("override fun onRequestPermissionsResult(")
    assertTrue("val trusted = intent.withOnlyInternalLink()" in onNewIntent)
    assertFalse("super.onNewIntent(intent)" in onNewIntent)
    assertFalse("setIntent(intent)" in onNewIntent)
  }
}
