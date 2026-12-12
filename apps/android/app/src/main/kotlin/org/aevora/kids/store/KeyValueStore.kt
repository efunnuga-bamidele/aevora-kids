package org.aevora.kids.store

/** String key-value storage. The app uses [KeystoreStore]; tests use an in-memory map. */
interface KeyValueStore {
    fun get(key: String): String?

    /** Writes synchronously: when this returns the value is on disk. */
    fun put(key: String, value: String?)
}
