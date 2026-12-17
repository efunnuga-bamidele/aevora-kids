package org.novrin.kids.sync

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.novrin.kids.store.EnrolmentState
import org.novrin.kids.store.Hex
import org.novrin.kids.store.ParentNumber
import org.novrin.kids.store.Settings
import java.io.IOException

/** Redeems a one-time setup code (DEVICE_SYNC.md section 1) and stores the result in the protected store. */
class Enroller(
    private val backend: Backend,
    private val settings: Settings,
    private val clock: Clock = Clock(System::currentTimeMillis),
) {
    /** [MALFORMED_CODE]: not 8 digits, refused without asking the server; [BAD_CODE]: the server refused it. */
    enum class Outcome { ENROLLED, ALREADY_ENROLLED, MALFORMED_CODE, BAD_CODE, TRY_LATER, OFFLINE, SERVER_ERROR, STORE_UNREADABLE }

    fun enrol(rawCode: String, model: String): Outcome = synchronized(SyncLock) {
        // First enrolment wins: a phone holding secrets (or whose store cannot be read) never enrols again.
        when (settings.enrolmentState) {
            EnrolmentState.ENROLLED -> return Outcome.ALREADY_ENROLLED
            EnrolmentState.STORE_UNREADABLE -> return Outcome.STORE_UNREADABLE
            EnrolmentState.NOT_ENROLLED -> Unit
        }
        val code = normaliseCode(rawCode) ?: return Outcome.MALFORMED_CODE
        val r = try { backend.enrol(code, model) } catch (e: IOException) { return Outcome.OFFLINE }
        when {
            r.code == 200 -> if (store(r.body)) Outcome.ENROLLED else Outcome.SERVER_ERROR
            r.code == 400 -> Outcome.BAD_CODE
            r.code == 429 -> Outcome.TRY_LATER
            else -> Outcome.SERVER_ERROR
        }
    }

    /** Writes every value, the HOTP secret last: it marks the phone enrolled. False if the response is malformed. */
    private fun store(json: String): Boolean {
        val o = try { Json.parseToJsonElement(json).jsonObject } catch (e: SerializationException) { return false } catch (e: IllegalArgumentException) { return false }
        val deviceId = o.str("device_id")?.takeIf(LOWERCASE_UUID::matches) ?: return false
        val childId = o.str("child_id")?.takeIf(LOWERCASE_UUID::matches) ?: return false
        val email = o.str("email") ?: return false
        val password = o.str("password")?.takeIf { it.isNotEmpty() } ?: return false
        val hotp = o.str("hotp_secret_hex")?.let(Hex::decodeOrNull)?.takeIf { it.size == SECRET_BYTES } ?: return false
        val totp = o.str("totp_secret_hex")?.let(Hex::decodeOrNull)?.takeIf { it.size == SECRET_BYTES } ?: return false
        val commandKey = o.str("command_key_hex")?.let(Hex::decodeOrNull)?.takeIf { it.size == COMMAND_KEY_BYTES } ?: return false
        val numbers = (o["parent_numbers"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.let(ParentNumber::normaliseOrNull) }
        settings.deviceId = deviceId
        settings.childId = childId
        settings.deviceEmail = email
        settings.devicePassword = password
        settings.totpSecret = totp
        settings.commandKey = commandKey
        settings.timeZone = o.str("time_zone")
        settings.parentNumbers = numbers.toSet()
        settings.hotpLastUsed = 0
        settings.pendingEnrolCode = null
        // Before the HOTP secret: the phone never counts as enrolled without its setup-mode hour, so a USB
        // setup's adb session is not cut off between enrolment and the caller re-applying the protections.
        settings.setupModeUntil = clock.nowMillis() + SETUP_MODE_AFTER_ENROLMENT_MS
        settings.hotpSecret = hotp
        return true
    }

    companion object {
        const val SECRET_BYTES = 20
        const val COMMAND_KEY_BYTES = 32
        /** Setup mode after a successful enrolment (Settings.isSetupMode). */
        const val SETUP_MODE_AFTER_ENROLMENT_MS = 60 * 60_000L
        private val SPACES_AND_DASHES = Regex("[\\s-]+")
        private val EIGHT_DIGITS = Regex("^[0-9]{8}$")

        /** "1234 5678" and "1234-5678" become "12345678"; null unless exactly 8 digits remain. */
        fun normaliseCode(raw: String): String? = raw.replace(SPACES_AND_DASHES, "").takeIf(EIGHT_DIGITS::matches)
    }
}
