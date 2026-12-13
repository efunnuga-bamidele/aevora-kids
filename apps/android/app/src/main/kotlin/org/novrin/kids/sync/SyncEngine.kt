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
            val verified = Commands.verify(key, cmd, now) == VerifyResult.OK
            val provisional = if (verified) "done" else "failed"
            // Recorded before running, so neither a crash part-way nor another run can ever run it again.
            settings.markCommandHandled(id, provisional)
            if (verified && cmd.kind == "release") {
                release(id)
                return true
            }
            val status = if (!verified) {
                // TODO(slice: tamper alerts): upload tamper events to the parent.
                settings.tamperEvents = settings.tamperEvents + 1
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
                settings.locked -> settings.bedtime = false // still locked: keep the apps suspended
                else -> actions.unlock()
            }
            // TODO(slice: learn-to-earn ledger): act on BONUS, as for SMS.
            "bonus" -> settings.recordPending(clock.nowMillis(), "BONUS", p["minutes"].toString())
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
            "status" -> heartbeat()
            "apply_rules" -> settings.rulesFetchedAt = 0L // due now: the rules step follows in this same cycle
        }
        true
    } catch (e: IOException) {
        throw e
    } catch (e: RuntimeException) {
        false
    }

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

        /**
         * Whether to fetch the rules this cycle. Unmetered: always. On mobile data only when due: never fetched
         * (0 after enrolment, boot or an `apply_rules` command), the clock went back, or [METERED_RULES_INTERVAL_MS] passed.
         */
        fun rulesDue(metered: Boolean, lastFetchedAt: Long, now: Long): Boolean =
            !metered || lastFetchedAt <= 0L || now < lastFetchedAt || now - lastFetchedAt >= METERED_RULES_INTERVAL_MS
    }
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
