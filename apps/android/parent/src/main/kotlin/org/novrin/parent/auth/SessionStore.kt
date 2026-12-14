package org.novrin.parent.auth

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A signed-in Supabase session. Never logged: [toString] hides the tokens. */
@Serializable
data class Session(
    val accessToken: String,
    val refreshToken: String,
    /** Epoch seconds when [accessToken] stops working. */
    val expiresAt: Long,
    val userId: String,
) {
    override fun toString() = "Session(user=$userId, expiresAt=$expiresAt)"
}

/** Where the session is kept between launches. */
interface SessionStore {
    fun load(): Session?
    fun save(session: Session)
    fun clear()
}

/** Encrypts and decrypts small blobs; on the phone with a key that never leaves the Android Keystore. */
interface BlobCipher {
    fun encrypt(plain: ByteArray): ByteArray
    fun decrypt(sealed: ByteArray): ByteArray
}

/** The session as one encrypted file (in no-backup storage on the phone). An unreadable file counts as signed out. */
class EncryptedFileSessionStore(private val file: File, private val cipher: BlobCipher) : SessionStore {
    private val json = Json { ignoreUnknownKeys = true }

    override fun load(): Session? {
        if (!file.exists()) return null
        return try {
            json.decodeFromString(Session.serializer(), cipher.decrypt(file.readBytes()).decodeToString())
        } catch (e: Exception) {
            file.delete()
            null
        }
    }

    override fun save(session: Session) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeBytes(cipher.encrypt(json.encodeToString(Session.serializer(), session).encodeToByteArray()))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    override fun clear() {
        file.delete()
    }
}

/** AES-GCM with a fresh IV per message: the IV length, the IV, then the ciphertext and tag. */
open class AesGcmCipher(private val key: () -> SecretKey) : BlobCipher {
    override fun encrypt(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val iv = c.iv
        val body = c.doFinal(plain)
        return ByteBuffer.allocate(1 + iv.size + body.size).put(iv.size.toByte()).put(iv).put(body).array()
    }

    override fun decrypt(sealed: ByteArray): ByteArray {
        val ivLen = sealed[0].toInt()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 1, ivLen))
        return c.doFinal(sealed, 1 + ivLen, sealed.size - 1 - ivLen)
    }
}

/** The AES-GCM key lives in the Android Keystore under [alias] and cannot be exported. */
class KeystoreCipher(private val alias: String = "novrin-parent-session") : AesGcmCipher({ keystoreKey(alias) })

private fun keystoreKey(alias: String): SecretKey {
    val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (ks.getKey(alias, null) as? SecretKey)?.let { return it }
    val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    gen.init(
        KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build(),
    )
    return gen.generateKey()
}
