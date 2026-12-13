package org.novrin.kids.setup

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.novrin.kids.setup.adb.AccountEntry
import org.novrin.kids.store.KeyValueStore
import org.novrin.kids.store.StoreUnreadableException

/**
 * [SetupNotes] in the app's encrypted store (type and name of each account, never a password). If the store cannot
 * be read the checklist still works, only without the saved list.
 */
class StoreSetupNotes(private val store: KeyValueStore) : SetupNotes {
    override var savedAccounts: List<AccountEntry>?
        get() = read(SAVED_ACCOUNTS)?.let(::decode)
        set(value) = write(SAVED_ACCOUNTS, value?.let(::encode))

    override var xiaomiDone: Boolean
        get() = read(XIAOMI_DONE)?.toBooleanStrictOrNull() ?: false
        set(value) = write(XIAOMI_DONE, value.takeIf { it }?.toString())

    override var cleanupPending: Boolean
        get() = read(CLEANUP_PENDING)?.toBooleanStrictOrNull() ?: false
        set(value) = write(CLEANUP_PENDING, value.takeIf { it }?.toString())

    override fun clear() {
        for (k in LIST_KEYS) write(k, null)
    }

    private fun read(key: String): String? = try { store.get(key) } catch (e: StoreUnreadableException) { null }

    private fun write(key: String, value: String?) {
        try { store.put(key, value) } catch (e: StoreUnreadableException) { /* see the class comment */ }
    }

    internal companion object {
        private const val SAVED_ACCOUNTS = "setup.saved_accounts"
        private const val XIAOMI_DONE = "setup.xiaomi_done"
        private const val CLEANUP_PENDING = "setup.cleanup_pending"

        /** What [clear] removes: the saved account list and the Xiaomi tick ([org.novrin.kids.store.Settings.forgetEndedSetupMode]). */
        internal val LIST_KEYS = listOf(SAVED_ACCOUNTS, XIAOMI_DONE)

        /** Every note, for a release ([org.novrin.kids.store.Settings.forgetPhoneSetup]). */
        internal val ALL_KEYS = LIST_KEYS + CLEANUP_PENDING

        private fun encode(accounts: List<AccountEntry>): String = buildJsonArray {
            for (a in accounts) add(buildJsonArray { add(JsonPrimitive(a.type)); add(JsonPrimitive(a.name)) })
        }.toString()

        private fun decode(json: String): List<AccountEntry>? = try {
            Json.parseToJsonElement(json).jsonArray.map {
                val pair = it as JsonArray
                AccountEntry(pair[0].jsonPrimitive.content, pair[1].jsonPrimitive.content)
            }
        } catch (e: SerializationException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        } catch (e: ClassCastException) {
            null
        } catch (e: IndexOutOfBoundsException) {
            null
        }
    }
}
