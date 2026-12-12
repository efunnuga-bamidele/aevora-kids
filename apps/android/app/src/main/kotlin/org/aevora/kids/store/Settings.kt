package org.aevora.kids.store

import org.aevora.kids.policy.Protection
import org.aevora.kids.rules.Phone

/** Typed view of everything the child app keeps locally. All values go through an encrypted [KeyValueStore]. */
class Settings(private val store: KeyValueStore) {

    /** Normalised (E.164) numbers allowed to send SMS commands. */
    var parentNumbers: Set<String>
        get() = store.get(PARENT_NUMBERS)?.split(',')?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()
        set(value) = store.put(PARENT_NUMBERS, value.map(Phone::normalise).sorted().joinToString(","))

    var hotpSecret: ByteArray?
        get() = store.get(HOTP_SECRET)?.let(Hex::decode)
        set(value) = store.put(HOTP_SECRET, value?.let(Hex::encode))

    /** Kept for the offline-unlock slice (SHARED_RULES.md 1.2). */
    var totpSecret: ByteArray?
        get() = store.get(TOTP_SECRET)?.let(Hex::decode)
        set(value) = store.put(TOTP_SECRET, value?.let(Hex::encode))

    /** Highest HOTP counter accepted so far; codes at or below it are rejected. */
    var hotpLastUsed: Long
        get() = store.get(HOTP_LAST_USED)?.toLong() ?: 0L
        set(value) = store.put(HOTP_LAST_USED, value.toString())

    fun isEnabled(p: Protection): Boolean = store.get(PROTECTION_PREFIX + p.name)?.toBooleanStrict() ?: true

    fun setEnabled(p: Protection, enabled: Boolean) = store.put(PROTECTION_PREFIX + p.name, enabled.toString())

    var locked: Boolean
        get() = store.get(LOCKED)?.toBooleanStrict() ?: false
        set(value) = store.put(LOCKED, value.toString())

    var bedtime: Boolean
        get() = store.get(BEDTIME)?.toBooleanStrict() ?: false
        set(value) = store.put(BEDTIME, value.toString())

    /** Packages this app suspended for LOCK/BEDTIME, so UNLOCK releases exactly those. */
    var suspendedPackages: Set<String>
        get() = store.get(SUSPENDED)?.split(',')?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()
        set(value) = store.put(SUSPENDED, value.sorted().joinToString(","))

    var rejectedSmsCodes: Int
        get() = store.get(REJECTED_CODES)?.toInt() ?: 0
        set(value) = store.put(REJECTED_CODES, value.toString())

    /** Commands recorded for later slices to act on, oldest first, as "epochMillis|COMMAND|argument". */
    val pendingCommands: List<String>
        get() = store.get(PENDING)?.lines()?.filter { it.isNotEmpty() } ?: emptyList()

    fun recordPending(epochMillis: Long, command: String, argument: String?) {
        val next = pendingCommands + "$epochMillis|$command|${argument ?: ""}"
        store.put(PENDING, next.takeLast(MAX_PENDING).joinToString("\n"))
    }

    private companion object {
        const val PARENT_NUMBERS = "parent_numbers"
        const val HOTP_SECRET = "hotp_secret"
        const val TOTP_SECRET = "totp_secret"
        const val HOTP_LAST_USED = "hotp_last_used"
        const val PROTECTION_PREFIX = "protection."
        const val LOCKED = "locked"
        const val BEDTIME = "bedtime"
        const val SUSPENDED = "suspended_packages"
        const val REJECTED_CODES = "rejected_sms_codes"
        const val PENDING = "pending_commands"
        const val MAX_PENDING = 50
    }
}

internal object Hex {
    fun encode(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    /** Lower- or upper-case hex, optionally with Postgres' `\x` bytea prefix; null if malformed. */
    fun decodeOrNull(s: String): ByteArray? {
        val h = s.trim().removePrefix("\\x")
        if (h.length % 2 != 0 || h.any { Character.digit(it, 16) < 0 }) return null
        return ByteArray(h.length / 2) { i -> h.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
    }

    fun decode(s: String): ByteArray = decodeOrNull(s) ?: error("malformed hex")
}
