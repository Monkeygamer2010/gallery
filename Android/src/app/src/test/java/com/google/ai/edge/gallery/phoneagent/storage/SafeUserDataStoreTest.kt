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

package com.google.ai.edge.gallery.phoneagent.storage

import com.google.ai.edge.gallery.UserDataKeyProvider
import com.google.ai.edge.gallery.data.DefaultChatSessionRepository
import com.google.ai.edge.gallery.data.SystemPromptRepository
import com.google.ai.edge.gallery.proto.ChatSessionProto
import com.google.ai.edge.gallery.proto.UserData
import java.io.File
import java.io.IOException
import java.security.InvalidKeyException
import java.security.ProviderException
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.IllegalBlockSizeException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The owner's chats and logins survive every way the phone's keystore can fail. */
class SafeUserDataStoreTest {
  @get:Rule val folder = TemporaryFolder()

  /** A keystore in memory. Each entry of [answers] replaces one answer: null is "no such key". */
  private class FakeKeys : UserDataKeyProvider {
    var key: SecretKey? = null
    var created = 0
    val answers = ArrayDeque<() -> SecretKey?>()

    override fun getKey(alias: String, blockMode: String, padding: String, createIfMissing: Boolean): SecretKey? {
      val current = if (answers.isEmpty()) key else answers.removeFirst()()
      if (current != null || !createIfMissing) return current
      created++
      return newKey().also { key = it }
    }

    fun fails(times: Int, error: () -> Exception) = repeat(times) { answers += { throw error() } }

    fun saysMissing(times: Int) = repeat(times) { answers += { null } }

    companion object {
      fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    }
  }

  private lateinit var file: File
  private val keys = FakeKeys()
  private val troubles = CopyOnWriteArrayList<StorageTrouble>()
  private var process: Job = Job()

  @Before
  fun setUp() {
    file = File(folder.root, "user_data.pb")
  }

  @After fun tearDown() = runBlocking { process.cancelAndJoin() }

  /** A new process: nothing in memory, only the file and the keystore are left. */
  private fun restart() = runBlocking {
    process.cancelAndJoin()
    process = Job()
    troubles.clear()
    safeUserDataStore(file, keys, listOf(0, 0), CoroutineScope(Dispatchers.IO + process), troubles::add)
  }

  private fun saveChat(id: String) = runBlocking<Unit> {
    restart().updateData { it.toBuilder().addChatSessions(ChatSessionProto.newBuilder().setSessionId(id)).build() }
  }

  private fun chats(data: UserData) = data.chatSessionsList.map { it.sessionId }

  private fun setAsideFiles() = folder.root.listFiles { f: File -> ".unreadable-" in f.name }!!.toList()

  private fun assertUnavailable(access: suspend () -> Unit) = runBlocking {
    try {
      access()
    } catch (e: IOException) {
      return@runBlocking
    }
    fail("the access should have been refused")
  }

  @Test
  fun theFileOf1023IsReadWithoutAKeyAndEncryptedByTheFirstChange() = runBlocking {
    val old = UserData.newBuilder().putSecrets("a", "b").addChatSessions(ChatSessionProto.newBuilder().setSessionId("old")).build()
    file.writeBytes(old.toByteArray())
    keys.fails(100) { ProviderException("busy") }
    assertEquals(old, restart().data.first())
    assertArrayEquals("reading changes nothing", old.toByteArray(), file.readBytes())

    // The first save can't encrypt: the plain file stays.
    val store = restart()
    assertUnavailable { store.updateData { it.toBuilder().clearSecrets().build() } }
    assertArrayEquals(old.toByteArray(), file.readBytes())

    keys.answers.clear()
    saveChat("new")
    assertTrue(file.readText().startsWith("v2:"))
    assertEquals(listOf("old", "new"), chats(restart().data.first()))
  }

  @Test
  fun aKeystoreErrorNeverTouchesTheFile() = runBlocking {
    saveChat("mine")
    val before = file.readBytes()
    val errors = listOf<() -> Exception>(
      { InvalidKeyException("Keystore operation failed") },
      { ProviderException("busy") },
      { IllegalBlockSizeException("operation pruned") },
    )
    for (error in errors) {
      val store = restart()
      keys.fails(30, error)
      assertUnavailable { store.data.first() }
      assertUnavailable { store.updateData { it.toBuilder().clearChatSessions().build() } }
      assertArrayEquals(before, file.readBytes())
      assertEquals(setOf(StorageTrouble.UNAVAILABLE), troubles.toSet())
      // The same process reads it once the keystore answers again.
      keys.answers.clear()
      assertEquals(listOf("mine"), chats(store.data.first()))
    }
    assertEquals("no key but the first", 1, keys.created)
    assertEquals(emptyList<File>(), setAsideFiles())
  }

  @Test
  fun aKeyThatLooksMissingForAMomentIsNotReplaced() = runBlocking {
    saveChat("mine")
    val before = file.readBytes()
    keys.saysMissing(2)
    assertEquals(listOf("mine"), chats(restart().data.first()))

    // Read well, then "missing" just when the change is encrypted.
    val store = restart()
    assertUnavailable {
      store.updateData {
        keys.saysMissing(1)
        it.toBuilder().clearChatSessions().build()
      }
    }
    assertArrayEquals(before, file.readBytes())
    assertEquals(1, keys.created)
  }

  @Test
  fun aSaveThatFailsLeavesTheOlderChatsAlone() = runBlocking {
    saveChat("mine")
    val store = restart()
    assertEquals(listOf("mine"), chats(store.data.first()))
    keys.fails(30) { InvalidKeyException("Keystore operation failed") }
    assertUnavailable { store.updateData { it.toBuilder().putSecrets("a", "b").build() } }
    keys.answers.clear()
    assertEquals(listOf("mine"), chats(store.updateData { it.toBuilder().putSecrets("a", "b").build() }))
    assertEquals(listOf("mine"), chats(restart().data.first()))
  }

  @Test
  fun aFullDiskIsReportedAndLeavesTheFileAlone() = runBlocking {
    saveChat("mine")
    val before = file.readBytes()
    val store = restart()
    assertEquals(listOf("mine"), chats(store.data.first()))
    // The store writes a new file next to the old one first; a folder in its place stops it.
    val inTheWay = File(folder.root, "user_data.pb.tmp/x").apply { parentFile!!.mkdirs(); createNewFile() }
    assertUnavailable { store.updateData { it.toBuilder().clearChatSessions().build() } }
    assertEquals(listOf(StorageTrouble.UNAVAILABLE), troubles.toList())
    assertArrayEquals(before, file.readBytes())
    inTheWay.parentFile!!.deleteRecursively()
    assertEquals(listOf("mine"), chats(restart().data.first()))
  }

  /** The app has to use this store, not the one that replaces the file. */
  @Test
  fun theAppUsesThisStore() {
    val module = File("src/main/java/com/google/ai/edge/gallery/di/AppModule.kt").readText()
    val userData = module.substringAfter("fun provideUserDataDataStore(").substringBefore("@Provides")
    assertTrue("safeUserDataStore(" in userData)
    assertFalse("ReplaceFileCorruptionHandler" in module)
  }

  @Test
  fun anUnreadableFileIsMovedAsideAndTheAppStartsEmpty() = runBlocking {
    val damage = listOf<() -> Unit>(
      { keys.key = FakeKeys.newKey() },
      { file.writeText(file.readText().dropLast(8)) },
      { file.writeText("v2:not base64!") },
      { file.writeText("v2:") },
      { keys.key = null },
    )
    for ((i, breakIt) in damage.withIndex()) {
      saveChat("mine")
      breakIt()
      val unreadable = file.readBytes()
      val store = restart()
      assertEquals("damage $i", emptyList<String>(), chats(store.data.first()))
      assertEquals(listOf(StorageTrouble.SET_ASIDE), troubles.toList())
      assertArrayEquals("kept as it was", unreadable, setAsideFiles().single().readBytes())
      store.updateData { it.toBuilder().addChatSessions(ChatSessionProto.newBuilder().setSessionId("next")).build() }
      assertEquals(listOf("next"), chats(restart().data.first()))
      runBlocking { process.cancelAndJoin() }
      folder.root.listFiles()!!.forEach { it.delete() }
    }
  }

  @Test
  fun aFileThatCanNotBeMovedAsideStays() = runBlocking {
    saveChat("mine")
    keys.key = FakeKeys.newKey()
    val before = file.readBytes()
    val stuck =
      object : File(file.path) {
        override fun renameTo(dest: File) = false
      }
    file = stuck
    val store = restart()
    assertUnavailable { store.data.first() }
    assertUnavailable { store.updateData { it.toBuilder().clearChatSessions().build() } }
    assertArrayEquals(before, file.readBytes())
    assertEquals(setOf(StorageTrouble.UNAVAILABLE), troubles.toSet())
  }

  @Test
  fun theChatListComesBackByItselfAndThePromptFallsBack() = runBlocking {
    saveChat("mine")
    val store = restart()
    keys.fails(3) { ProviderException("busy") }
    // One failed read (three tries), a pause of a second, then the list.
    assertEquals(listOf("mine"), withTimeout(20_000) { DefaultChatSessionRepository(store).chatSessions.first() }.map { it.sessionId })

    val prompts = SystemPromptRepository(restart())
    keys.fails(30) { ProviderException("busy") }
    assertNull(prompts.getCustomSystemPrompt("task").first())
    prompts.updateSystemPrompt("task", "new") // no crash
    keys.answers.clear()
    assertFalse(chats(restart().data.first()).isEmpty())
  }
}
