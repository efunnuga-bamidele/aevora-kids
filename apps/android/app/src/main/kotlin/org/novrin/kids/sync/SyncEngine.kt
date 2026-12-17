package org.novrin.kids.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.novrin.kids.data.DataDecisions
import org.novrin.kids.policy.DeviceActions
import org.novrin.kids.policy.DeviceControls
import org.novrin.kids.rules.Commands
import org.novrin.kids.rules.SignedCommand
import org.novrin.kids.rules.VerifyResult
import org.novrin.kids.store.EnrolmentState
import org.novrin.kids.store.ParentNumber
import org.novrin.kids.store.Settings
import java.io.IOException
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Process-wide lock: one sync cycle or enrolment at a time. The periodic, "now" and Wi-Fi jobs and the
 * Set-up button can all start at once; without it two runs could both execute one command or both send
 * and drop the same upload.
 */
object SyncLock

/**
 * One sync cycle (DEVICE_SYNC.md section 3): heartbeat, commands, rules, uploads, in that order.
 * A network failure (no response) ends the cycle; the next cycle carries on.
 */
class SyncEngine(
    private val backend: Backend,
    private val settings: Settings,
    private val actions: DeviceActions,
    private val clock: Clock,
    private val battery: () -> Int? = { null },
    /** True when Device Owner protections are on (uninstall blocked); null when unknown. */
    private val isProtected: () -> Boolean? = { null },
    /** True on mobile data: the rules are then fetched only when [rulesDue]. */
    private val metered: () -> Boolean = { false },
    /** After a `setup_mode` command changed [Settings.setupModeUntil]: re-apply the protections and schedule the end. */
    private val setupModeChanged: () -> Unit = {},
    /**
     * After a `release` command was acked: undo every Device Owner policy and give up Device Owner
     * ([org.novrin.kids.policy.PolicyManager.release]), and cancel the app's jobs. The engine then forgets the enrolment.
     */
    private val released: () -> Unit = {},
    /** The installed apps for the `device_app` list (DEVICE_SYNC.md 3.5); null skips the upload. */
    private val apps: AppSource? = null,
    /** Finds the phone for a `locate` command; null acks it failed. */
    private val locator: Locator? = null,
    /**
     * After an `approve_install` command opened [Settings.installApprovedUntil]: re-apply the protections (installs
     * allowed), schedule the end and tell the child which app was approved.
     */
    private val installApproved: (appName: String, minutes: Int) -> Unit = { _, _ -> },
    /** Every installed package, the snapshot an `approve_install` window opens with; the default (none) ends it at the next check. */
    private val installedPackages: () -> Set<String> = { emptySet() },
    /** After a command was refused for a bad signature (a tamper event), once per command: alert the parents by SMS. */
    private val onTamper: () -> Unit = {},
) {
    enum class Outcome { NOT_ENROLLED, OK, OFFLINE, AUTH_FAILED, RELEASED }

    fun cycle(): Outcome = synchronized(SyncLock) {
        if (settings.enrolmentState != EnrolmentState.ENROLLED) return Outcome.NOT_ENROLLED
        val deviceId = settings.deviceId ?: return Outcome.NOT_ENROLLED
        val childId = settings.childId ?: return Outcome.NOT_ENROLLED
        try {
            step { heartbeat() }
            var releasedNow = false
            step { releasedNow = commands(deviceId) }
            if (releasedNow) return Outcome.RELEASED
            if (rulesDue(metered(), settings.rulesFetchedAt, clock.nowMillis())) step { rules(childId) }
            uploads()
            step { appList(deviceId) }
            Outcome.OK
        } catch (e: AuthException) {
            Outcome.AUTH_FAILED
        } catch (e: IOException) {
            Outcome.OFFLINE
        }
    }

    /** Runs [block]; a server error (HTTP status) skips only this step, a network failure ends the cycle. */
    private inline fun step(block: () -> Unit) {
        try { block() } catch (e: HttpStatusException) { /* skip this step; retried next cycle */ }
    }

    private fun heartbeat() {
        val body = buildJsonObject { put("p_battery", battery()); put("p_push_token", JsonNull); put("p_protected", isProtected()) }
        backend.rest("POST", "/rest/v1/rpc/device_heartbeat", body.toString())
    }

    /** Returns true when a `release` command ran: nothing more is done, not even the commands after it. */
    private fun commands(deviceId: String): Boolean {
        val key = settings.commandKey ?: return false
        val json = backend.rest("GET", "/rest/v1/command?device_id=eq.$deviceId&status=eq.queued&order=created_at.asc" +
            "&select=id,device_id,kind,payload,signature")
        for (o in Json.parseToJsonElement(json).jsonArray.map { it.jsonObject }) {
            val id = o.str("id") ?: continue
            if (!LOWERCASE_UUID.matches(id)) {
                // Never stored or run. The ack RPC takes a uuid, so the server will most likely refuse it.
                try { ack(id, "failed") } catch (e: HttpStatusException) { /* nothing more to do */ }
                continue
            }
            // Check and mark happen under [SyncLock], so no other run can pass this point with the same id.
            val prior = settings.handledCommands[id]
            if (prior != null) { ack(id, prior); continue } // never run twice; only finish the ack
            val cmd = SignedCommand(
                id = id,
                deviceId = o.str("device_id") ?: "",
                kind = o.str("kind") ?: "",
                payload = (o["payload"] as? JsonObject)?.mapValues { payloadValue(it.value) } ?: emptyMap(),
                signature = o.str("signature") ?: "",
            )
            val now = Instant.ofEpochMilli(clock.nowMillis()).truncatedTo(ChronoUnit.SECONDS).toString()
            val result = Commands.verify(key, cmd, now)
            val verified = result == VerifyResult.OK
            val provisional = if (verified) "done" else "failed"
            // Recorded before running, so neither a crash part-way nor another run can ever run it again.
            settings.markCommandHandled(id, provisional)
            if (verified && cmd.kind == "release") {
                release(id)
                return true
            }
            val status = if (!verified) {
                settings.tamperEvents = settings.tamperEvents + 1
                // Only a bad signature alerts the parents: an expired command is the normal result of a long time offline.
                if (result == VerifyResult.BAD_SIGNATURE) try { onTamper() } catch (e: RuntimeException) { /* an alert must never stop the sync */ }
                "failed"
            } else {
                if (execute(cmd)) "done" else "failed"
            }
            if (status != provisional) settings.markCommandHandled(id, status)
            ack(id, status)
        }
        return false
    }

    /**
     * Acks first, so the parent sees the release: afterwards this phone holds no credentials to report with. A failed ack
     * does not stop the release; the parent asked for it, and a phone left half-controlled is the worse outcome.
     */
    private fun release(id: String) {
        try { ack(id, "done") } catch (e: IOException) { /* released anyway */ }
        try { settings.released = true } catch (e: RuntimeException) { /* PolicyManager.release marks it again */ }
        try { released() } catch (e: RuntimeException) { /* each undo step is already guarded; forget the enrolment regardless */ }
        try { settings.forgetEnrolment() } catch (e: RuntimeException) { /* the store cannot be read: no secret is usable either */ }
    }

    private fun ack(id: String, status: String) {
        backend.rest("POST", "/rest/v1/rpc/device_ack_command",
            buildJsonObject { put("p_command_id", id); put("p_status", status) }.toString())
    }

    /** The same actions as the SMS commands. Returns false if the action failed. */
    private fun execute(cmd: SignedCommand): Boolean = try {
        val p = cmd.payload
        when (cmd.kind) {
            "lock" -> actions.lock()
            "unlock" -> actions.unlock()
            "bedtime" -> when {
                p["on"] == true -> actions.startBedtime()
                else -> actions.endBedtime() // a LOCK in force stays
            }
            // Verified: an integer 1..240, today's fun bonus (Africa/Lagos).
            "bonus" -> actions.addBonus((p.getValue("minutes") as Number).toInt())
            // Verified: mode on or off, or add with an integer mb 1..2048 (today's bonus, Africa/Lagos).
            "data" -> when (p["mode"]) {
                "on" -> settings.dataOff = false
                "off" -> settings.dataOff = true
                "add" -> settings.addDataBonus(DataDecisions.lagosDate(clock.nowMillis()), (p.getValue("mb") as Number).toLong())
            }
            "setup_mode" -> {
                // Verified: an integer 0..240. 0 ends setup mode now.
                settings.setupModeUntil = clock.nowMillis() + (p.getValue("minutes") as Number).toLong() * 60_000L
                setupModeChanged()
            }
            "approve_install" -> {
                // Verified: minutes 1..240 counted from now, app_name 1-100 characters, package optional.
                val minutes = (p.getValue("minutes") as Number).toInt()
                val name = p.getValue("app_name") as String
                settings.openInstallApproval(name, minutes, clock.nowMillis(), installedPackages())
                try {
                    installApproved(name, minutes)
                } catch (e: RuntimeException) {
                    // Not re-applied or its end not scheduled: close the window again (acked failed; the next re-apply blocks).
                    settings.endInstallApproval()
                    throw e
                }
            }
            "status" -> heartbeat()
            "apply_rules" -> settings.rulesFetchedAt = 0L // due now: the rules step follows in this same cycle
            "locate" -> return locate(cmd.deviceId)
        }
        true
    } catch (e: IOException) {
        throw e
    } catch (e: RuntimeException) {
        false
    }

    /**
     * Uploads one fix to `device_location`. False (acked failed) when there is no locator or no fix, or the upload
     * fails. Coordinates are never logged.
     */
    private fun locate(deviceId: String): Boolean {
        val fix = locator?.currentFix() ?: return false
        val body = buildJsonObject {
            put("device_id", deviceId); put("lat", fix.lat); put("lng", fix.lng); put("accuracy_m", fix.accuracyM)
            put("at", Instant.ofEpochMilli(fix.atMillis).truncatedTo(ChronoUnit.SECONDS).toString())
        }
        return try {
            backend.rest("POST", "/rest/v1/device_location?on_conflict=device_id", body.toString(), MERGE)
            true
        } catch (e: IOException) {
            false
        }
    }

    /**
     * The installed-app list (`device_app`): upserts every launchable app plus the apps Novrin hid for a ban (they leave
     * the launcher, and their rows must stay so the parent can lift the ban), then deletes the rows of packages gone.
     * At most once per [APPS_INTERVAL_MS] unless the set changed; on mobile data only if never uploaded.
     */
    private fun appList(deviceId: String) {
        val source = apps ?: return
        val launchable = source.launchable()
        val hidden = settings.controlsHidden.filter { p -> launchable.none { it.pkg == p } }.mapNotNull(source::app)
        val list = (launchable + hidden).filter { it.pkg != DeviceControls.SELF && DeviceControls.isPackageName(it.pkg) }
            .distinctBy { it.pkg }.sortedBy { it.pkg }
        if (list.isEmpty()) return // never wipe the parent's list on a failed read
        val digest = sha256(deviceId + "\n" + list.joinToString("\n") { it.pkg })
        val now = clock.nowMillis()
        val last = settings.appsUploadedAt
        val due = last <= 0L || now < last || now - last >= APPS_INTERVAL_MS || digest != settings.appsUploadedDigest
        if (!due || (metered() && last > 0L)) return
        val rows = JsonArray(list.map { a ->
            buildJsonObject { put("device_id", deviceId); put("package", a.pkg); put("label", a.label.take(200)); put("system", a.system) }
        })
        backend.rest("POST", "/rest/v1/device_app?on_conflict=device_id,package", rows.toString(), MERGE)
        backend.rest("DELETE", "/rest/v1/device_app?device_id=eq.$deviceId&package=not.in.(${list.joinToString(",") { it.pkg }})")
        settings.appsUploadedAt = now
        settings.appsUploadedDigest = digest
    }

    private fun sha256(s: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun rules(childId: String) {
        for ((table, path) in listOf(
            "rule_set" to "/rest/v1/rule_set?child_id=eq.$childId",
            "data_rule" to "/rest/v1/data_rule?child_id=eq.$childId",
            "approved_contact" to "/rest/v1/approved_contact?child_id=eq.$childId",
        )) {
            settings.cacheRules(table, backend.rest("GET", path))
        }
        // The install and USB controls are protection flags: set now, so every later re-apply keeps them.
        DeviceControls.parse(settings.cachedRules("rule_set")).writeFlags(settings)
        val numbers = Json.parseToJsonElement(backend.rest("GET", "/rest/v1/parent_number?select=phone,can_send_sms_commands"))
            .jsonArray.map { it.jsonObject }
            .filter { (it["can_send_sms_commands"] as? JsonPrimitive)?.booleanOrNull == true }
            .mapNotNull { it.str("phone")?.let(ParentNumber::normaliseOrNull) }
        // Never replace with an empty list: that would silently cut off SMS control. Keep the old one and say so.
        settings.parentNumbersMissing = numbers.isEmpty()
        if (numbers.isNotEmpty()) settings.parentNumbers = numbers.toSet()
        settings.rulesFetchedAt = clock.nowMillis()
    }

    /**
     * Oldest first. Stops at the first item that fails and keeps it; an [AuthException] ends the cycle.
     * An item is dropped only when the endpoint itself rejects it (400, 409, 422) [MAX_UPLOAD_ATTEMPTS] times.
     */
    private fun uploads() {
        while (true) {
            val queue = UploadQueue(settings)
            val item = queue.peek() ?: return
            try {
                backend.rest("POST", item.getValue("path").let { (it as JsonPrimitive).content },
                    item.getValue("body").toString(), mapOf("Prefer" to (item.str("prefer") ?: "")))
            } catch (e: HttpStatusException) {
                if (e.code !in REJECTED) return
                val attempts = ((item["attempts"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0) + 1
                if (attempts < MAX_UPLOAD_ATTEMPTS) {
                    queue.replaceFirst(JsonObject(item + ("attempts" to JsonPrimitive(attempts))))
                    return
                }
            }
            queue.removeFirst()
        }
    }

    companion object {
        const val MAX_UPLOAD_ATTEMPTS = 3
        const val METERED_RULES_INTERVAL_MS = 6 * 60 * 60 * 1000L
        private val REJECTED = setOf(400, 409, 422)
        const val APPS_INTERVAL_MS = 24 * 60 * 60 * 1000L
        private val MERGE = mapOf("Prefer" to "resolution=merge-duplicates")

        /**
         * Whether to fetch the rules this cycle. Unmetered: always. On mobile data only when due: never fetched
         * (0 after enrolment, boot or an `apply_rules` command), the clock went back, or [METERED_RULES_INTERVAL_MS] passed.
         */
        fun rulesDue(metered: Boolean, lastFetchedAt: Long, now: Long): Boolean =
            !metered || lastFetchedAt <= 0L || now < lastFetchedAt || now - lastFetchedAt >= METERED_RULES_INTERVAL_MS
    }
}

/** An installed app as listed in `device_app`. */
data class InstalledApp(val pkg: String, val label: String, val system: Boolean)

/** The phone's apps, behind an interface so tests can fake them. */
interface AppSource {
    /** Apps with a launcher activity. */
    fun launchable(): List<InstalledApp>

    /** One installed app, hidden ones included; null if not installed. */
    fun app(pkg: String): InstalledApp?
}

/** A position fix. */
data class Fix(val lat: Double, val lng: Double, val accuracyM: Double, val atMillis: Long)

/** Finds the phone; blocks up to its timeout. Null when there is no fix. */
fun interface Locator {
    fun currentFix(): Fix?
}

/** Store-and-forward queue (DEVICE_SYNC.md 3.4), kept in the protected store. */
class UploadQueue(private val settings: Settings) {
    private fun items(): List<JsonObject> =
        settings.uploadQueueJson?.let { Json.parseToJsonElement(it).jsonArray.map { e -> e.jsonObject } } ?: emptyList()

    val size: Int get() = items().size

    fun peek(): JsonObject? = items().firstOrNull()

    fun removeFirst() { settings.uploadQueueJson = JsonArray(items().drop(1)).toString() }

    fun replaceFirst(item: JsonObject) { settings.uploadQueueJson = JsonArray(listOf(item) + items().drop(1)).toString() }

    /** Adds [body] for POST [path]. Inserts get a client UUID `id` so a retried upload is ignored. */
    fun enqueue(path: String, body: JsonObject, upsert: Boolean = false) {
        val withId = if (upsert || body.containsKey("id")) body else JsonObject(body + ("id" to JsonPrimitive(UUID.randomUUID().toString())))
        val item = buildJsonObject {
            put("path", path)
            put("prefer", if (upsert) "resolution=merge-duplicates" else "resolution=ignore-duplicates")
            put("body", withId)
        }
        settings.uploadQueueJson = JsonArray(items() + item).toString()
    }
}
