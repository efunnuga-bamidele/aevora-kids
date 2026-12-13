package org.aevora.kids.store

/** String key-value storage. The app uses [KeystoreStore]; tests use an in-memory map. */
interface KeyValueStore {
    /** @throws StoreUnreadableException if a stored value cannot be decrypted. */
    fun get(key: String): String?

    /**
     * Writes synchronously: when this returns the value is on disk.
     * @throws StoreUnreadableException if the encryption key is gone while encrypted values remain.
     */
    fun put(key: String, value: String?)
}

/** The encrypted settings exist but cannot be read (e.g. the Keystore key was lost). Callers fail closed. */
class StoreUnreadableException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
