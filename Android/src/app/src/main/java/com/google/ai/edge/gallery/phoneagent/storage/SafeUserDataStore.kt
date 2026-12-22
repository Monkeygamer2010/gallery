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

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.widget.Toast
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import com.google.ai.edge.gallery.EncryptedUserDataSerializer
import com.google.ai.edge.gallery.UserDataKeyProvider
import com.google.ai.edge.gallery.proto.UserData
import com.google.protobuf.InvalidProtocolBufferException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay

/** What the owner is told when their saved data could not be read or written. */
enum class StorageTrouble(val message: String) {
  UNAVAILABLE(
    "Saved chats, prompts and logins can't be read or changed right now. Nothing was deleted. " +
      "If this keeps happening, free some storage or restart the phone."
  ),
  SET_ASIDE("Saved chats, prompts and logins could not be read any more and start empty. The old file was kept."),
}

/**
 * The store of the owner's chats, Hugging Face token, skill secrets, MCP logins and system prompts.
 *
 * Upstream's [EncryptedUserDataSerializer] encrypts it with a key in the phone's keystore. It reports
 * every keystore error as a damaged file, and its store replaces a damaged file with an empty one: a
 * keystore that fails for a moment would cost the owner everything. Here such an error leaves the
 * file alone and the next access tries again. Only a file that is really unreadable is given up, and
 * then it is moved aside, not overwritten.
 */
internal fun safeUserDataStore(
  file: File,
  keys: UserDataKeyProvider = KeystoreKeys,
  retryDelaysMs: List<Long> = listOf(100, 200),
  scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
  onTrouble: (StorageTrouble) -> Unit = {},
): DataStore<UserData> {
  val serializer = SafeUserDataSerializer(keys, retryDelaysMs, onTrouble)
  val store =
    DataStoreFactory.create(
      serializer = serializer,
      corruptionHandler =
        ReplaceFileCorruptionHandler {
          serializer.setAside(file)
          UserData.getDefaultInstance()
        },
      scope = scope,
      produceFile = { file },
    )
  return object : DataStore<UserData> by store {
    override suspend fun updateData(transform: suspend (UserData) -> UserData): UserData =
      try {
        store.updateData(transform)
      } catch (e: IOException) { // also a full disk; the old file is still in place
        onTrouble(StorageTrouble.UNAVAILABLE)
        throw e
      }
  }
}

private class SafeUserDataSerializer(
  private val keys: UserDataKeyProvider,
  private val retryDelaysMs: List<Long>,
  private val onTrouble: (StorageTrouble) -> Unit,
) : Serializer<UserData> {
  private class KeyMissing : GeneralSecurityException("The key of the stored data does not exist")

  /** False while an encrypted file is in place: a new key would make it unreadable for good. */
  @Volatile private var mayCreateKey = true

  private val inner =
    EncryptedUserDataSerializer(
      keyProvider = { alias, blockMode, padding, createIfMissing ->
        keys.getKey(alias, blockMode, padding, createIfMissing && mayCreateKey) ?: throw KeyMissing()
      }
    )

  override val defaultValue: UserData = inner.defaultValue

  // The store reads the file before every write, so [mayCreateKey] is always up to date.
  override suspend fun readFrom(input: InputStream): UserData {
    val bytes = input.readBytes()
    if (!isEncrypted(bytes)) return inner.readFrom(bytes.inputStream()) // written by 1.0.23
    mayCreateKey = false
    if (!isWellFormed(bytes)) throw CorruptionException("The stored data is damaged")
    var failure: Throwable? = null
    var keyMissing = 0
    for (attempt in 0..retryDelaysMs.size) {
      try {
        return inner.readFrom(bytes.inputStream())
      } catch (e: CorruptionException) {
        failure = e.cause
        // The key works and the content is wrong, so trying again can't help.
        if (failure is AEADBadTagException || failure is InvalidProtocolBufferException) throw e
        if (failure is KeyMissing) keyMissing++
      } catch (e: ProviderException) {
        failure = e
      }
      retryDelaysMs.getOrNull(attempt)?.let { delay(it) }
    }
    // The keystore answered every time, and the answer was that there is no such key.
    if (keyMissing > retryDelaysMs.size) throw CorruptionException("The key of the stored data is gone", failure)
    onTrouble(StorageTrouble.UNAVAILABLE)
    throw IOException("The keystore did not answer; the stored data was left as it is", failure)
  }

  override suspend fun writeTo(t: UserData, output: OutputStream) {
    try {
      inner.writeTo(t, output)
    } catch (e: GeneralSecurityException) {
      throw IOException(NOT_ENCRYPTED, e)
    } catch (e: ProviderException) {
      throw IOException(NOT_ENCRYPTED, e)
    }
  }

  /** Moves the unreadable [file] out of the way. If that fails it stays, and so does the error. */
  fun setAside(file: File) {
    if (file.exists() && !file.renameTo(File("${file.path}.unreadable-${System.currentTimeMillis()}"))) {
      onTrouble(StorageTrouble.UNAVAILABLE)
      throw IOException("Could not move the unreadable file aside")
    }
    mayCreateKey = true
    onTrouble(StorageTrouble.SET_ASIDE)
  }

  private fun isEncrypted(bytes: ByteArray) =
    bytes.size >= PREFIX.length && String(bytes, 0, PREFIX.length, Charsets.US_ASCII) == PREFIX

  /** Base64 of: length of the IV, IV, ciphertext with a 16-byte tag. */
  private fun isWellFormed(bytes: ByteArray): Boolean {
    val payload =
      try {
        Base64.getDecoder().decode(bytes.copyOfRange(PREFIX.length, bytes.size))
      } catch (e: IllegalArgumentException) {
        return false
      }
    val ivLength = payload.firstOrNull()?.toInt() ?: return false
    return ivLength in 12..16 && payload.size >= 1 + ivLength + 16
  }

  private companion object {
    const val PREFIX = "v2:"
    const val NOT_ENCRYPTED = "Could not encrypt; the stored data was left as it is"
  }
}

/**
 * The same keys as upstream's provider, read with `getKey`: it answers null only when the key does
 * not exist and throws when the keystore fails, while upstream's `getEntry` can't tell the two apart.
 */
private object KeystoreKeys : UserDataKeyProvider {
  private const val KEYSTORE = "AndroidKeyStore"

  @Synchronized
  override fun getKey(alias: String, blockMode: String, padding: String, createIfMissing: Boolean): SecretKey? {
    val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
    (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
    if (!createIfMissing) return null
    val spec =
      KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(blockMode)
        .setEncryptionPaddings(padding)
        .build()
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
  }
}

/** Shows a [StorageTrouble] on whatever screen is open, at most once every ten seconds. */
class StorageNotice(private val context: Context) {
  private var lastShownMs = Long.MIN_VALUE / 2

  fun show(trouble: StorageTrouble) {
    Handler(Looper.getMainLooper()).post {
      val now = SystemClock.elapsedRealtime()
      if (trouble == StorageTrouble.UNAVAILABLE && now - lastShownMs < 10_000) return@post
      lastShownMs = now
      Toast.makeText(context, trouble.message, Toast.LENGTH_LONG).show()
    }
  }
}

/**
 * The result of [access], or null when the stored data can't be read or written right now. The store
 * has told the owner already, so the caller only has to go on without crashing. Callers that would
 * delete or replace something because of the answer must not use this.
 */
inline fun <T> unlessStorageFails(access: () -> T): T? =
  try {
    access()
  } catch (e: IOException) {
    null
  }

/** For `retryWhen` on a flow of stored data: waits, longer each time, and reads again. */
suspend fun retryStoredData(cause: Throwable, attempt: Long): Boolean {
  if (cause !is IOException) return false
  delay(minOf(30_000, 1_000 * (attempt + 1)))
  return true
}
