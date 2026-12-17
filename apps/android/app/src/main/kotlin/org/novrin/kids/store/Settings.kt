package org.novrin.kids.store

import org.novrin.kids.policy.Protection
import org.novrin.kids.setup.StoreSetupNotes
import java.time.LocalDate
import java.time.LocalDateTime

/** Whether this phone holds its SMS command secret. Shown on the status screen. */
enum class EnrolmentState { ENROLLED, NOT_ENROLLED, STORE_UNREADABLE }

/** Typed view of everything the child app keeps locally. All values go through an encrypted [KeyValueStore]. */
class Settings(private val store: KeyValueStore) {

    /** Normalised (E.164) numbers allowed to send SMS commands. Values that are not phone numbers are dropped. */
    var parentNumbers: Set<String>
        get() = store.get(PARENT_NUMBERS)?.split(',')?.filter { ParentNumber.normaliseOrNull(it) == it }?.toSet() ?: emptySet()
        set(value) = store.put(PARENT_NUMBERS, value.mapNotNull(ParentNumber::normaliseOrNull).distinct().sorted().joinToString(","))

    /** The last sync got no usable parent number, so the previous list was kept. Shown on the status screen. */
    var parentNumbersMissing: Boolean
        get() = store.get(PARENT_NUMBERS_MISSING)?.toBooleanStrict() ?: false
        set(value) = store.put(PARENT_NUMBERS_MISSING, value.toString())

    /** Enrolled once a HOTP secret is stored; [EnrolmentState.STORE_UNREADABLE] if the store cannot be decrypted. */
    val enrolmentState: EnrolmentState
        get() = try {
            if (hotpSecret != null) EnrolmentState.ENROLLED else EnrolmentState.NOT_ENROLLED
        } catch (e: StoreUnreadableException) {
            EnrolmentState.STORE_UNREADABLE
        }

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

    /** On by default, and on if the store cannot be read (fail closed). */
    fun isEnabled(p: Protection): Boolean = try {
        store.get(PROTECTION_PREFIX + p.name)?.toBooleanStrict() ?: true
    } catch (e: StoreUnreadableException) {
        true
    }

    fun setEnabled(p: Protection, enabled: Boolean) = store.put(PROTECTION_PREFIX + p.name, enabled.toString())

    /**
     * Epoch millis until which setup mode lasts after enrolment or a `setup_mode` command; 0 when none.
     * See [isSetupMode].
     */
    var setupModeUntil: Long
        get() = store.get(SETUP_MODE_UNTIL)?.toLongOrNull() ?: 0L
        set(value) = store.put(SETUP_MODE_UNTIL, value.takeIf { it > 0L }?.toString())

    /**
     * The on-phone setup made this phone Device Owner, so its setup mode ends at [setupModeUntil] even before the phone
     * is linked. Unset on QR and laptop setups, whose setup mode lasts until enrolment. Kept when the end passes.
     */
    var setupModeEndsUnenrolled: Boolean
        get() = store.get(SETUP_MODE_ENDS_UNENROLLED)?.toBooleanStrict() ?: false
        set(value) = store.put(SETUP_MODE_ENDS_UNENROLLED, value.takeIf { it }?.toString())

    /**
     * Setup mode lifts [Protection.DEBUGGING] and [Protection.MODIFY_ACCOUNTS] so a grown-up can finish a USB setup and
     * sign accounts back in. On while the phone is not enrolled (unless [setupModeEndsUnenrolled]), or while [now] is
     * before [setupModeUntil] and no more than the longest setup mode (240 minutes, plus a margin) ahead of it: an end
     * further away means the clock was set back. Off when the store cannot be read (fail closed).
     */
    fun isSetupMode(now: Long): Boolean = try {
        (enrolmentState == EnrolmentState.NOT_ENROLLED && !setupModeEndsUnenrolled) || setupModeOpen(setupModeUntil, now)
    } catch (e: StoreUnreadableException) {
        false
    }

    /**
     * Clears [setupModeUntil] once it no longer gives setup mode at [now], so a clock set back later cannot bring the
     * setup mode back, and with it the on-phone setup's saved account list: accounts can no longer be added. Nothing
     * when the store cannot be read.
     */
    fun forgetEndedSetupMode(now: Long) {
        try {
            val until = setupModeUntil
            if (until != 0L && !setupModeOpen(until, now)) {
                setupModeUntil = 0L
                for (k in StoreSetupNotes.LIST_KEYS) store.put(k, null)
            }
        } catch (e: StoreUnreadableException) {
            // Never setup mode (isSetupMode); nothing to clear.
        }
    }

    /** Forgets the on-phone setup's notes (saved account list included), for a release. */
    fun forgetPhoneSetup() {
        for (k in StoreSetupNotes.ALL_KEYS) store.put(k, null)
        store.put(SETUP_MODE_ENDS_UNENROLLED, null)
    }

    private fun setupModeOpen(until: Long, now: Long) = now < until && until - now <= MAX_SETUP_MODE_MS

    /**
     * Epoch millis until which a parent's `approve_install` lets one app be installed; 0 when none. While open,
     * [Protection.INSTALL_APPS] is lifted ([isInstallApproved]); the first new app installed ends it
     * ([endInstallApprovalAfterInstall]).
     */
    var installApprovedUntil: Long
        get() = store.get(INSTALL_APPROVED_UNTIL)?.toLongOrNull() ?: 0L
        set(value) = store.put(INSTALL_APPROVED_UNTIL, value.takeIf { it > 0L }?.toString())

    /** The app the parent approved, as the child named it: for the status screen. Null when none. */
    var installApprovedApp: String?
        get() = store.get(INSTALL_APPROVED_APP)
        set(value) = store.put(INSTALL_APPROVED_APP, value)

    /** The minutes the parent approved (1-240): bounds the window against a clock set back ([isInstallApproved]). */
    var installApprovedMinutes: Int
        get() = store.get(INSTALL_APPROVED_MINUTES)?.toIntOrNull() ?: 0
        set(value) = store.put(INSTALL_APPROVED_MINUTES, value.takeIf { it > 0 }?.toString())

    /**
     * The packages installed when the window opened. A package not in it ends the approval ([endInstallApprovalIfNewApp]),
     * so the first new app ends it even when the package receiver was not running. Null when none was saved.
     */
    var installApprovedSnapshot: Set<String>?
        get() = store.get(INSTALL_APPROVED_SNAPSHOT)?.split(',')?.filter { it.isNotEmpty() }?.toSet()
        set(value) = store.put(INSTALL_APPROVED_SNAPSHOT, value?.joinToString(","))

    /**
     * Opens an `approve_install` window of [minutes] from [now] for [appName], with [installed] (every installed package) as
     * its snapshot. The snapshot and minutes are written before the end, so the window is never open without them.
     */
    fun openInstallApproval(appName: String, minutes: Int, now: Long, installed: Set<String>) {
        installApprovedSnapshot = installed
        installApprovedMinutes = minutes
        installApprovedApp = appName
        installApprovedUntil = now + minutes * 60_000L
    }

    /**
     * An install approval is open at [now]: before [installApprovedUntil] and no more than the approved minutes plus a
     * margin ahead of it (a clock set back does not stretch it). Off when the store cannot be read (fail closed).
     */
    fun isInstallApproved(now: Long): Boolean = try {
        installApprovalOpen(installApprovedUntil, now)
    } catch (e: StoreUnreadableException) {
        false
    }

    /** Clears an approval that is no longer open at [now], so a clock set back later cannot reopen it. */
    fun forgetEndedInstallApproval(now: Long) {
        try {
            val until = installApprovedUntil
            if (until != 0L && !installApprovalOpen(until, now)) endInstallApproval()
        } catch (e: StoreUnreadableException) {
            // Never approved (isInstallApproved); nothing to clear.
        }
    }

    fun endInstallApproval() {
        installApprovedUntil = 0L
        installApprovedApp = null
        installApprovedMinutes = 0
        installApprovedSnapshot = null
    }

    /**
     * An app [pkg] was newly installed (not an update) at [now]: one approval lets exactly one app in, so an open
     * approval ends here. Returns whether it did; the caller then re-applies the protections.
     */
    fun endInstallApprovalAfterInstall(pkg: String, now: Long): Boolean {
        if (pkg == SELF_PACKAGE || !isInstallApproved(now)) return false
        endInstallApproval()
        return true
    }

    /**
     * Ends a recorded approval if [installed] holds a package (not Novrin) missing from its snapshot: the backstop for
     * [endInstallApprovalAfterInstall] on every re-apply and the periodic check. With no snapshot the approval ends
     * (fail closed). Returns whether it ended one.
     */
    fun endInstallApprovalIfNewApp(installed: Set<String>, now: Long): Boolean {
        if (!isInstallApproved(now)) return false
        val snapshot = installApprovedSnapshot
        if (snapshot != null && (installed - snapshot - SELF_PACKAGE).isEmpty()) return false
        endInstallApproval()
        return true
    }

    private fun installApprovalOpen(until: Long, now: Long): Boolean {
        val minutes = installApprovedMinutes.takeIf { it in 1..MAX_INSTALL_APPROVAL_MINUTES } ?: MAX_INSTALL_APPROVAL_MINUTES
        return now < until && until - now <= (minutes + INSTALL_APPROVAL_MARGIN_MINUTES) * 60_000L
    }

    var locked: Boolean
        get() = store.get(LOCKED)?.toBooleanStrict() ?: false
        set(value) = store.put(LOCKED, value.toString())

    /** A BEDTIME command is in force (until [bedtimeUntil]); the schedule evaluation clears it once that has passed. */
    val bedtime: Boolean get() = bedtimeUntil != null

    /** v0.2.8's BEDTIME flag (its apps in [suspendedPackages]); null when absent. Only the one-time migration reads it. */
    val legacyBedtime: Boolean? get() = store.get(BEDTIME)?.let { it.toBooleanStrictOrNull() ?: false }

    fun forgetLegacyBedtime() = store.put(BEDTIME, null)

    /** Local Africa/Lagos time a BEDTIME command ends at (SHARED_RULES.md 4.4); null when none. */
    var bedtimeUntil: LocalDateTime?
        get() = store.get(BEDTIME_UNTIL)?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }
        set(value) = store.put(BEDTIME_UNTIL, value?.toString())

    /** Packages the schedule (SHARED_RULES.md 4.3) suspended, so only those are released when it lifts them. */
    var scheduleSuspended: Set<String>
        get() = packageSet(SCHEDULE_SUSPENDED)
        set(value) = store.put(SCHEDULE_SUSPENDED, value.sorted().joinToString(",").ifEmpty { null })

    /** Bonus fun minutes (`BONUS N`) for [date], an Africa/Lagos date; 0 for any other date. */
    fun funBonusMinutes(date: LocalDate): Int = datedInt(FUN_BONUS, date)

    /** Adds [minutes] to [date]'s fun bonus. A bonus kept for any other date is dropped. */
    fun addFunBonus(date: LocalDate, minutes: Int) = store.put(FUN_BONUS, "$date|${funBonusMinutes(date) + minutes}")

    /** Fun minutes used on [date] as last measured; 0 for any other date. */
    fun funMinutesUsed(date: LocalDate): Int = datedInt(FUN_USED, date)

    fun setFunMinutesUsed(date: LocalDate, minutes: Int) = store.put(FUN_USED, "$date|$minutes")

    /** Clears the schedule's command state (bedtime, bonus, usage) and its suspended list, for a release. */
    fun forgetSchedule() {
        for (k in listOf(BEDTIME_UNTIL, SCHEDULE_SUSPENDED, FUN_BONUS, FUN_USED)) store.put(k, null)
    }

    private fun datedInt(key: String, date: LocalDate): Int {
        val v = store.get(key) ?: return 0
        return if (v.substringBefore('|') == date.toString()) v.substringAfter('|').toIntOrNull() ?: 0 else 0
    }

    /** Packages this app suspended for LOCK/BEDTIME, so UNLOCK releases exactly those. */
    var suspendedPackages: Set<String>
        get() = store.get(SUSPENDED)?.split(',')?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()
        set(value) = store.put(SUSPENDED, value.sorted().joinToString(","))

    /** `DATA OFF` is in force: every app but the always-allowed ones is blocked on mobile data (SHARED_RULES.md 3.3). */
    var dataOff: Boolean
        get() = store.get(DATA_OFF)?.toBooleanStrict() ?: false
        set(value) = store.put(DATA_OFF, value.takeIf { it }?.toString())

    /** Bonus MB (`DATA +N`) for [date], an Africa/Lagos date; 0 for any other date. */
    fun dataBonusMb(date: LocalDate): Long {
        val v = store.get(DATA_BONUS) ?: return 0L
        return if (v.substringBefore('|') == date.toString()) v.substringAfter('|').toLongOrNull() ?: 0L else 0L
    }

    /** Adds [mb] to [date]'s bonus. A bonus kept for any other date is dropped. */
    fun addDataBonus(date: LocalDate, mb: Long) = store.put(DATA_BONUS, "$date|${dataBonusMb(date) + mb}")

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

    // ---------- Supabase enrolment and sync (docs/specs/DEVICE_SYNC.md) ----------

    var deviceId: String?
        get() = store.get(DEVICE_ID)
        set(value) = store.put(DEVICE_ID, value)

    var childId: String?
        get() = store.get(CHILD_ID)
        set(value) = store.put(CHILD_ID, value)

    var deviceEmail: String?
        get() = store.get(DEVICE_EMAIL)
        set(value) = store.put(DEVICE_EMAIL, value)

    var devicePassword: String?
        get() = store.get(DEVICE_PASSWORD)
        set(value) = store.put(DEVICE_PASSWORD, value)

    /** HMAC-SHA256 key that signs this device's commands (32 bytes). */
    var commandKey: ByteArray?
        get() = store.get(COMMAND_KEY)?.let(Hex::decode)
        set(value) = store.put(COMMAND_KEY, value?.let(Hex::encode))

    var timeZone: String?
        get() = store.get(TIME_ZONE)
        set(value) = store.put(TIME_ZONE, value)

    var accessToken: String?
        get() = store.get(ACCESS_TOKEN)
        set(value) = store.put(ACCESS_TOKEN, value)

    var refreshToken: String?
        get() = store.get(REFRESH_TOKEN)
        set(value) = store.put(REFRESH_TOKEN, value)

    /** Epoch millis at which [accessToken] expires; 0 if unknown. */
    var accessTokenExpiresAt: Long
        get() = store.get(ACCESS_EXPIRES)?.toLong() ?: 0L
        set(value) = store.put(ACCESS_EXPIRES, value.toString())

    /** A setup code from the QR admin extras, waiting for the sync worker to redeem it. */
    var pendingEnrolCode: String?
        get() = store.get(PENDING_ENROL_CODE)
        set(value) = store.put(PENDING_ENROL_CODE, value)

    /** Commands already handled (id to "done" or "failed"), oldest first; at most [MAX_DONE_COMMANDS]. */
    val handledCommands: Map<String, String>
        get() = store.get(DONE_COMMANDS)?.split(',')?.filter { it.contains('=') }
            ?.associate { it.substringBefore('=') to it.substringAfter('=') } ?: emptyMap()

    fun markCommandHandled(id: String, status: String) {
        val next = (handledCommands - id).entries.map { "${it.key}=${it.value}" } + "$id=$status"
        store.put(DONE_COMMANDS, next.takeLast(MAX_DONE_COMMANDS).joinToString(","))
    }

    /** Commands refused for a bad signature, expiry, unknown kind or bad payload. */
    var tamperEvents: Int
        get() = store.get(TAMPER_EVENTS)?.toInt() ?: 0
        set(value) = store.put(TAMPER_EVENTS, value.toString())

    /** Last fetched rules (raw JSON from the server), used while offline. */
    fun cachedRules(table: String): String? = store.get(RULES_PREFIX + table)

    fun cacheRules(table: String, json: String) = store.put(RULES_PREFIX + table, json)

    /** Epoch millis of the last complete rules fetch; 0 means due now (after enrolment, boot or `apply_rules`). */
    var rulesFetchedAt: Long
        get() = store.get(RULES_FETCHED_AT)?.toLong() ?: 0L
        set(value) = store.put(RULES_FETCHED_AT, value.toString())

    /** Store-and-forward upload queue as a JSON array, oldest first. */
    var uploadQueueJson: String?
        get() = store.get(UPLOAD_QUEUE)
        set(value) = store.put(UPLOAD_QUEUE, value)

    /**
     * Epoch millis at which the self-update cleared DISALLOW_INSTALL_APPS for an install session; 0 when no install
     * holds it cleared. Written before the restriction is cleared, so a process killed mid-install is recovered from.
     */
    var installRestrictionLiftedAt: Long
        get() = store.get(INSTALL_LIFTED_AT)?.toLong() ?: 0L
        set(value) = store.put(INSTALL_LIFTED_AT, value.takeIf { it != 0L }?.toString())

    /**
     * A `release` command removed Novrin's control from this phone: protections are never re-applied
     * ([org.novrin.kids.policy.PolicyManager.applyProtections] finishes the release instead) and the status screen
     * offers to uninstall. Kept by [forgetEnrolment].
     */
    var released: Boolean
        get() = store.get(RELEASED)?.toBooleanStrict() ?: false
        set(value) = store.put(RELEASED, value.toString())

    /** Novrin turned location on for Locate (it was off), so the release turns it back off. */
    var locationTurnedOn: Boolean
        get() = store.get(LOCATION_TURNED_ON)?.toBooleanStrict() ?: false
        set(value) = store.put(LOCATION_TURNED_ON, value.takeIf { it }?.toString())

    /** Packages suspended for the parent's `off` app control, so only those are released when it is lifted. */
    var controlsSuspended: Set<String>
        get() = packageSet(CONTROLS_SUSPENDED)
        set(value) = store.put(CONTROLS_SUSPENDED, value.sorted().joinToString(","))

    /** Packages hidden for the parent's `banned` app control. */
    var controlsHidden: Set<String>
        get() = packageSet(CONTROLS_HIDDEN)
        set(value) = store.put(CONTROLS_HIDDEN, value.sorted().joinToString(","))

    /** Packages blocked from uninstall for the parent's `protected_apps`. */
    var controlsUninstallBlocked: Set<String>
        get() = packageSet(CONTROLS_UNINSTALL_BLOCKED)
        set(value) = store.put(CONTROLS_UNINSTALL_BLOCKED, value.sorted().joinToString(","))

    private fun packageSet(key: String) = store.get(key)?.split(',')?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()

    /** Novrin's Private DNS host is in force with the setting locked; false when safe browsing is off, failed or suspended. */
    var safeBrowsingActive: Boolean
        get() = store.get(SAFE_BROWSING_ACTIVE)?.toBooleanStrict() ?: false
        set(value) = store.put(SAFE_BROWSING_ACTIVE, value.takeIf { it }?.toString())

    /**
     * Epoch millis until which safe browsing stays off because its Private DNS was unreachable
     * ([org.novrin.kids.policy.SafeBrowsingWatch]); 0 when not suspended. Ends early when the parent's controls change
     * ([safeBrowsingSuspendedDigest]).
     */
    var safeBrowsingSuspendedUntil: Long
        get() = store.get(SAFE_BROWSING_SUSPENDED_UNTIL)?.toLongOrNull() ?: 0L
        set(value) = store.put(SAFE_BROWSING_SUSPENDED_UNTIL, value.takeIf { it != 0L }?.toString())

    /** Digest of the parent's device controls when safe browsing was suspended ([org.novrin.kids.policy.DeviceControls.digest]). */
    var safeBrowsingSuspendedDigest: String?
        get() = store.get(SAFE_BROWSING_SUSPENDED_DIGEST)
        set(value) = store.put(SAFE_BROWSING_SUSPENDED_DIGEST, value)

    /** Consecutive offline syncs whose probe found Novrin's Private DNS broken while plain DNS worked. */
    var privateDnsBrokenCount: Int
        get() = store.get(PRIVATE_DNS_BROKEN_COUNT)?.toIntOrNull() ?: 0
        set(value) = store.put(PRIVATE_DNS_BROKEN_COUNT, value.takeIf { it != 0 }?.toString())

    /** Epoch millis of the last installed-app list upload (`device_app`); 0 when never. */
    var appsUploadedAt: Long
        get() = store.get(APPS_UPLOADED_AT)?.toLongOrNull() ?: 0L
        set(value) = store.put(APPS_UPLOADED_AT, value.takeIf { it != 0L }?.toString())

    /** Digest of the device id and package set last uploaded, so a changed set is uploaded again. */
    var appsUploadedDigest: String?
        get() = store.get(APPS_UPLOADED_DIGEST)
        set(value) = store.put(APPS_UPLOADED_DIGEST, value)

    /** Keys of the mobile-data warnings already shown in their current periods ([org.novrin.kids.rules.DataWarnings]). */
    var dataWarningsGiven: Set<String>
        get() = store.get(DATA_WARNINGS_GIVEN)?.split(',')?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()
        set(value) = store.put(DATA_WARNINGS_GIVEN, value.takeIf { it.isNotEmpty() }?.sorted()?.joinToString(","))

    /** Clears every secret and the enrolment, so this phone can no longer act on a command (SMS or sync). */
    fun forgetEnrolment() {
        for (k in listOf(
            HOTP_SECRET, TOTP_SECRET, HOTP_LAST_USED, COMMAND_KEY, DEVICE_ID, CHILD_ID, DEVICE_EMAIL, DEVICE_PASSWORD,
            ACCESS_TOKEN, REFRESH_TOKEN, ACCESS_EXPIRES, PENDING_ENROL_CODE, PARENT_NUMBERS, PARENT_NUMBERS_MISSING,
            SETUP_MODE_UNTIL, LOCKED, BEDTIME, BEDTIME_UNTIL, FUN_BONUS, FUN_USED, SUSPENDED, DATA_OFF, DATA_BONUS, PENDING, UPLOAD_QUEUE, RULES_FETCHED_AT, INSTALL_LIFTED_AT,
            INSTALL_APPROVED_UNTIL, INSTALL_APPROVED_APP, INSTALL_APPROVED_MINUTES, INSTALL_APPROVED_SNAPSHOT, INSTALL_ASK_TIMES,
            APPS_UPLOADED_AT, APPS_UPLOADED_DIGEST, DATA_WARNINGS_GIVEN,
        ) + listOf("rule_set", "data_rule", "approved_contact").map { RULES_PREFIX + it }) {
            store.put(k, null)
        }
    }

    /** Epoch millis of the child's recent "Ask to install" requests, for [org.novrin.kids.sync.InstallAsk]'s limit. */
    var installAskTimes: List<Long>
        get() = longList(INSTALL_ASK_TIMES)
        set(value) = store.put(INSTALL_ASK_TIMES, value.joinToString(",").ifEmpty { null })

    // ---------- SMS status replies and tamper alerts (org.novrin.kids.sms) ----------

    /** Epoch millis of recent STATUS replies, for [org.novrin.kids.sms.SmsLimits.replyAllowed]. */
    var smsReplyTimes: List<Long>
        get() = longList(SMS_REPLY_TIMES)
        set(value) = store.put(SMS_REPLY_TIMES, value.joinToString(",").ifEmpty { null })

    /** Epoch millis of wrong SMS codes in the current 10-minute window. */
    var wrongCodeTimes: List<Long>
        get() = longList(WRONG_CODE_TIMES)
        set(value) = store.put(WRONG_CODE_TIMES, value.joinToString(",").ifEmpty { null })

    /** Epoch millis until which every SMS code is refused after too many wrong ones; 0 when none. */
    var codesPausedUntil: Long
        get() = store.get(CODES_PAUSED_UNTIL)?.toLongOrNull() ?: 0L
        set(value) = store.put(CODES_PAUSED_UNTIL, value.takeIf { it != 0L }?.toString())

    /** Tamper alerts raised (kind, epoch millis), for their rate limit. */
    var smsAlertLog: List<Pair<String, Long>>
        get() = store.get(SMS_ALERT_LOG)?.split(',')?.mapNotNull { e ->
            e.substringAfter('|').toLongOrNull()?.let { e.substringBefore('|') to it }
        } ?: emptyList()
        set(value) = store.put(SMS_ALERT_LOG, value.joinToString(",") { "${it.first}|${it.second}" }.ifEmpty { null })

    /**
     * Tamper alerts not yet sent, oldest first. Stored one per line as `number TAB text TAB raisedAtMillis`. A line
     * from before alerts carried a time (no third field) is dropped on read: its age is unknown, and it is not worth
     * risking a days-old alert reaching a parent as if it were new.
     */
    var smsAlertEntries: List<QueuedAlert>
        get() = store.get(SMS_ALERT_QUEUE)?.lines()?.mapNotNull { line ->
            val f = line.split('\t')
            val at = f.getOrNull(2)?.toLongOrNull()
            if (f.size == 3 && at != null) QueuedAlert(f[0], f[1], at) else null
        } ?: emptyList()
        set(value) = store.put(
            SMS_ALERT_QUEUE,
            value.joinToString("\n") { "${it.to}\t${it.text.replace('\n', ' ').replace('\t', ' ')}\t${it.raisedAt}" }.ifEmpty { null },
        )

    /** The queued alerts as (parent number, text), without their times. */
    val smsAlertQueue: List<Pair<String, String>> get() = smsAlertEntries.map { it.to to it.text }

    private fun longList(key: String) = store.get(key)?.split(',')?.mapNotNull { it.toLongOrNull() } ?: emptyList()

    private companion object {
        const val RELEASED = "released"
        const val LOCATION_TURNED_ON = "location_turned_on"
        const val PARENT_NUMBERS = "parent_numbers"
        const val PARENT_NUMBERS_MISSING = "parent_numbers_missing"
        const val HOTP_SECRET = "hotp_secret"
        const val TOTP_SECRET = "totp_secret"
        const val HOTP_LAST_USED = "hotp_last_used"
        const val PROTECTION_PREFIX = "protection."
        const val SETUP_MODE_UNTIL = "setup_mode_until"
        const val SETUP_MODE_ENDS_UNENROLLED = "setup_mode_ends_unenrolled"
        /** A `setup_mode` command allows at most 240 minutes; 5 more for clock drift. */
        const val MAX_SETUP_MODE_MS = (240 + 5) * 60_000L
        const val INSTALL_APPROVED_UNTIL = "install_approved_until"
        const val INSTALL_APPROVED_APP = "install_approved_app"
        const val INSTALL_APPROVED_MINUTES = "install_approved_minutes"
        const val INSTALL_APPROVED_SNAPSHOT = "install_approved_snapshot"
        const val INSTALL_ASK_TIMES = "install_ask_times"
        /** The longest `approve_install` window (DEVICE_SYNC.md 4: minutes 1-240). */
        const val MAX_INSTALL_APPROVAL_MINUTES = 240
        /** Minutes of clock drift an open window tolerates beyond its approved minutes. */
        const val INSTALL_APPROVAL_MARGIN_MINUTES = 5
        private const val SELF_PACKAGE = "org.novrin.kids"
        const val LOCKED = "locked"
        const val BEDTIME = "bedtime"
        const val BEDTIME_UNTIL = "bedtime_until"
        const val SCHEDULE_SUSPENDED = "schedule_suspended"
        const val FUN_BONUS = "fun_bonus"
        const val FUN_USED = "fun_used"
        const val SUSPENDED = "suspended_packages"
        const val DATA_OFF = "data_off"
        const val DATA_BONUS = "data_bonus"
        const val REJECTED_CODES = "rejected_sms_codes"
        const val PENDING = "pending_commands"
        const val MAX_PENDING = 50
        const val DEVICE_ID = "device_id"
        const val CHILD_ID = "child_id"
        const val DEVICE_EMAIL = "device_email"
        const val DEVICE_PASSWORD = "device_password"
        const val COMMAND_KEY = "command_key"
        const val TIME_ZONE = "time_zone"
        const val ACCESS_TOKEN = "access_token"
        const val REFRESH_TOKEN = "refresh_token"
        const val ACCESS_EXPIRES = "access_token_expires_at"
        const val PENDING_ENROL_CODE = "pending_enrol_code"
        const val DONE_COMMANDS = "done_command_ids"
        const val MAX_DONE_COMMANDS = 500
        const val TAMPER_EVENTS = "tamper_events"
        const val RULES_PREFIX = "rules."
        const val RULES_FETCHED_AT = "rules_fetched_at"
        const val UPLOAD_QUEUE = "upload_queue"
        const val INSTALL_LIFTED_AT = "install_restriction_lifted_at"
        const val CONTROLS_SUSPENDED = "controls_suspended"
        const val CONTROLS_HIDDEN = "controls_hidden"
        const val CONTROLS_UNINSTALL_BLOCKED = "controls_uninstall_blocked"
        const val APPS_UPLOADED_AT = "apps_uploaded_at"
        const val APPS_UPLOADED_DIGEST = "apps_uploaded_digest"
        const val SAFE_BROWSING_ACTIVE = "safe_browsing_active"
        const val SAFE_BROWSING_SUSPENDED_UNTIL = "safe_browsing_suspended_until"
        const val SAFE_BROWSING_SUSPENDED_DIGEST = "safe_browsing_suspended_digest"
        const val PRIVATE_DNS_BROKEN_COUNT = "private_dns_broken_count"
        const val SMS_REPLY_TIMES = "sms_reply_times"
        const val WRONG_CODE_TIMES = "sms_wrong_code_times"
        const val CODES_PAUSED_UNTIL = "sms_codes_paused_until"
        const val SMS_ALERT_LOG = "sms_alert_log"
        const val SMS_ALERT_QUEUE = "sms_alert_queue"
        const val DATA_WARNINGS_GIVEN = "data_warnings_given"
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

/** A tamper alert waiting to be sent: [text] is the base text, [raisedAt] when it was raised (epoch millis). */
data class QueuedAlert(val to: String, val text: String, val raisedAt: Long)
