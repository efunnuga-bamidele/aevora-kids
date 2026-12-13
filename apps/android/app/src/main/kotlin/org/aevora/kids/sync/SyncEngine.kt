package org.aevora.kids.sync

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
import org.aevora.kids.policy.DeviceActions
import org.aevora.kids.rules.Commands
import org.aevora.kids.rules.SignedCommand
import org.aevora.kids.rules.VerifyResult
import org.aevora.kids.store.EnrolmentState
import org.aevora.kids.store.ParentNumber
import org.aevora.kids.store.Settings
import java.io.IOException
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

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
) {
    enum class Outcome { NOT_ENROLLED, OK, OFFLINE }

    fun cycle(): Outcome {
        if (settings.enrolmentState != EnrolmentState.ENROLLED) return Outcome.NOT_ENROLLED
        val deviceId = settings.deviceId ?: return Outcome.NOT_ENROLLED
        val childId = settings.childId ?: return Outcome.NOT_ENROLLED
        return try {
            step { heartbeat() }
            step { commands(deviceId) }
            step { rules(childId) }
            uploads()
            Outcome.OK
        } catch (e: IOException) {
            Outcome.OFFLINE
        }
    }

    /** Runs [block]; a server error (HTTP status) skips only this step, a network failure ends the cycle. */
    private inline fun step(block: () -> Unit) {
        try { block() } catch (e: HttpStatusException) { /* skip this step; retried next cycle */ }
    }

    private fun heartbeat() {
        val body = buildJsonObject { put("p_battery", battery()); put("p_push_token", JsonNull) }
        backend.rest("POST", "/rest/v1/rpc/device_heartbeat", body.toString())
    }

    private fun commands(deviceId: String) {
        val key = settings.commandKey ?: return
        val json = backend.rest("GET", "/rest/v1/command?device_id=eq.$deviceId&status=eq.queued&order=created_at.asc" +
            "&select=id,device_id,kind,payload,signature")
        for (o in Json.parseToJsonElement(json).jsonArray.map { it.jsonObject }) {
            val id = o.str("id") ?: continue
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
            val status = if (Commands.verify(key, cmd, now) != VerifyResult.OK) {
                // TODO(slice: tamper alerts): upload tamper events to the parent.
                settings.tamperEvents = settings.tamperEvents + 1
                "failed"
            } else {
                // Recorded before running, so a crash part-way can never run it again.
                settings.markCommandHandled(id, "done")
                if (execute(cmd)) "done" else "failed"
            }
            settings.markCommandHandled(id, status)
            ack(id, status)
        }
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
            // TODO(slice: learn-to-earn ledger / VPN data firewall): act on BONUS and DATA, as for SMS.
            "bonus" -> settings.recordPending(clock.nowMillis(), "BONUS", p["minutes"].toString())
            "data" -> settings.recordPending(clock.nowMillis(), "DATA",
                if (p["mode"] == "add") "+${p["mb"]}" else p["mode"].toString().uppercase())
            "status" -> heartbeat()
            "apply_rules" -> Unit // the rules step follows in this same cycle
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
        val numbers = Json.parseToJsonElement(backend.rest("GET", "/rest/v1/parent_number?select=phone,can_send_sms_commands"))
            .jsonArray.map { it.jsonObject }
            .filter { (it["can_send_sms_commands"] as? JsonPrimitive)?.booleanOrNull == true }
            .mapNotNull { it.str("phone")?.let(ParentNumber::normaliseOrNull) }
        settings.parentNumbers = numbers.toSet()
    }

    /** Oldest first; stops on a network failure or a server-side (5xx, 429, 401) error, drops items the server rejects for good. */
    private fun uploads() {
        while (true) {
            val queue = UploadQueue(settings)
            val item = queue.peek() ?: return
            try {
                backend.rest("POST", item.getValue("path").let { (it as JsonPrimitive).content },
                    item.getValue("body").toString(), mapOf("Prefer" to (item.str("prefer") ?: "")))
            } catch (e: HttpStatusException) {
                if (e.code >= 500 || e.code == 429 || e.code == 401 || e.code == 408) return
            }
            queue.removeFirst()
        }
    }
}

/** Store-and-forward queue (DEVICE_SYNC.md 3.4), kept in the protected store. */
class UploadQueue(private val settings: Settings) {
    private fun items(): List<JsonObject> =
        settings.uploadQueueJson?.let { Json.parseToJsonElement(it).jsonArray.map { e -> e.jsonObject } } ?: emptyList()

    val size: Int get() = items().size

    fun peek(): JsonObject? = items().firstOrNull()

    fun removeFirst() { settings.uploadQueueJson = JsonArray(items().drop(1)).toString() }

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
