package org.novrin.kids.store

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Settings and secrets encrypted with an AES-256-GCM key held in the Android Keystore (the key never
 * leaves it). Each value is stored as base64(iv || ciphertext) with its preference name as associated
 * data, so values cannot be moved between names. Nothing is stored in plain text.
 *
 * A new key is only created while nothing is stored. If the key is lost or a value does not decrypt,
 * [get] and [put] throw [StoreUnreadableException] rather than replacing the key, which would make every
 * stored value unreadable for good.
 */
class KeystoreStore(context: Context) : KeyValueStore {
    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun get(key: String): String? {
        val stored = prefs.getString(key, null) ?: return null
        try {
            val bytes = Base64.getDecoder().decode(stored)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
            cipher.updateAAD(key.toByteArray(Charsets.UTF_8))
            return String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
        } catch (e: GeneralSecurityException) {
            throw StoreUnreadableException("setting $key does not decrypt", e)
        } catch (e: IllegalArgumentException) {
            throw StoreUnreadableException("setting $key is not valid base64", e)
        } catch (e: ProviderException) {
            // Android Keystore reports some hardware failures as this RuntimeException (seen on MediaTek phones).
            throw StoreUnreadableException("Keystore failed reading setting $key", e)
        }
    }

    override fun put(key: String, value: String?) {
        val editor = prefs.edit()
        if (value == null) {
            editor.remove(key)
        } else {
            val sealed = try {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.ENCRYPT_MODE, key())
                cipher.updateAAD(key.toByteArray(Charsets.UTF_8))
                cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            } catch (e: GeneralSecurityException) {
                throw StoreUnreadableException("cannot encrypt setting $key", e)
            } catch (e: ProviderException) {
                throw StoreUnreadableException("Keystore failed encrypting setting $key", e)
            }
            editor.putString(key, Base64.getEncoder().encodeToString(sealed))
        }
        check(editor.commit()) { "could not write setting $key" }
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(ALIAS, null) as SecretKey?)?.let { return it }
        // Never replace a lost key while encrypted values remain: they would all fail to decrypt from then on.
        if (prefs.all.isNotEmpty()) throw StoreUnreadableException("Keystore key missing but encrypted settings exist")
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private companion object {
        const val FILE = "novrin_secure"
        const val ALIAS = "novrin_store_v1"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
