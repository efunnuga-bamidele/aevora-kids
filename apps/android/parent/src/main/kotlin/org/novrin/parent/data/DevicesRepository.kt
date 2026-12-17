package org.novrin.parent.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.novrin.kids.rules.Codes
import org.novrin.kids.rules.Commands
import org.novrin.kids.rules.SignedCommand
import org.novrin.parent.auth.SignIn
import org.novrin.parent.domain.DeviceCommands
import java.io.IOException
import java.time.Instant
import java.util.UUID

@Serializable data class ChildNameRow(val id: String, val name: String)

@Serializable data class CommandRow(
    val id: String,
    val kind: String,
    val payload: JsonObject? = null,
    val status: String,
    @SerialName("created_at") val createdAt: String,
) {
    /** The payload as plain values (numbers as Long), for [DeviceCommands.describe]. */
    fun payloadValues(): Map<String, Any?> = payload.orEmpty().mapValues { (_, e) ->
        (e as? JsonPrimitive)?.let { p -> if (p.isString) p.content else p.booleanOrNull ?: p.longOrNull ?: p.content }
    }
}

@Serializable data class LocationRow(
    val lat: Double,
    val lng: Double,
    @SerialName("accuracy_m") val accuracyM: Double? = null,
    val at: String,
)

@Serializable private data class OwnerRow(@SerialName("owner_status") val ownerStatus: String, val platform: String, @SerialName("child_id") val childId: String)
@Serializable private data class CommandKeyRow(@SerialName("command_key") val commandKey: String)
@Serializable private data class HotpRow(@SerialName("hotp_secret") val hotpSecret: String)
@Serializable private data class TotpRow(@SerialName("totp_secret") val totpSecret: String)
@Serializable private data class NewCodeRow(@SerialName("device_id") val deviceId: String? = null, val code: String, @SerialName("expires_at") val expiresAt: String)
@Serializable private data class IdRow(val id: String)

/**
 * The server's refusals in plain words that say what to do. The raised texts are the database functions'
 * (supabase/migrations/20261213100000_device_enrolment.sql), which PostgREST returns as code P0001 with the text as message.
 * Raw server text is never shown: anything not listed here gets the caller's own [fallback].
 */
object DeviceErrors {
    const val ALREADY_LINKED = "This device is already linked, or was removed. Refresh the list."
    const val NOT_YOUR_CHILD = "This child is not on your account. Sign out and in again."
    const val DEVICE_GONE = "This device is no longer on your account. Refresh the list."
    const val CHOOSE_PLATFORM = "Choose Android or Windows."
    const val NOT_ALLOWED = "Your account is not allowed to do that. Sign out and in again."

    fun plain(code: Int, errorCode: String?, serverMessage: String?, fallback: String): String {
        val raised = serverMessage?.trim()?.lowercase().orEmpty()
        return when {
            errorCode == "P0001" && raised == "device not found or already enrolled" -> ALREADY_LINKED
            errorCode == "P0001" && raised == "not your child" -> NOT_YOUR_CHILD
            errorCode == "P0001" && raised == "device not found" -> DEVICE_GONE
            errorCode == "P0001" && raised == "platform must be android or windows" -> CHOOSE_PLATFORM
            errorCode == "42501" || code == 403 -> NOT_ALLOWED  // row-level security said no
            else -> fallback
        }
    }

    fun plain(e: HttpException, fallback: String) = plain(e.code, e.errorCode, e.serverMessage, fallback)
}

/** The Devices tab: each child with their devices. */
data class DeviceList(
    val children: List<ChildNameRow>,
    val devices: List<DeviceRow>,
    val released: Set<String>,
    val fetchedAtMs: Long,
    val fromCache: Boolean,
)

/** One device's page. [child] is the child's name, null if it could not be read. */
data class DeviceDetail(
    val device: DeviceRow,
    val child: String?,
    val commands: List<CommandRow>,
    val released: Boolean,
    val location: LocationRow?,
    val fetchedAtMs: Long,
    val fromCache: Boolean,
) {
    /** "Tobi's android phone", as the website names a device. */
    val name get() = "${child ?: "the child"}'s ${(org.novrin.parent.domain.Devices.PLATFORM_LABELS[device.platform] ?: device.platform).lowercase()}"
    /** Released phones and pending or retired devices take no commands. */
    val controllable get() = !released && (device.ownerStatus == "active" || device.ownerStatus == "lost")
    val waiting get() = commands.any { DeviceCommands.isWaiting(it.status) }
}

/** What a write answered: a message to show, or an error in the website's words. */
sealed interface Outcome {
    data class Done(val message: String? = null) : Outcome
    data class Failed(val message: String) : Outcome
}

sealed interface CodeOutcome {
    data class Ok(val code: EnrolCode) : CodeOutcome
    data class Failed(val message: String) : CodeOutcome
}

/** A set-up code for a pending device. */
data class EnrolCode(val deviceId: String, val platform: String, val childName: String?, val code: String, val expiresAt: String)

/** What the Devices screens read and do; [DevicesRepository] in the app, a fake in the screens' tests. */
interface DevicesSource {
    fun list(): DeviceList
    fun detail(id: String): DeviceDetail?
    fun sendCommand(deviceId: String, kind: String, input: Map<String, String> = emptyMap()): Outcome
    fun addDevice(child: ChildNameRow, platform: String): CodeOutcome
    fun renewCode(device: DeviceRow, childName: String?): CodeOutcome
    fun deletePending(device: DeviceRow): Outcome
    fun setOwnerStatus(deviceId: String, status: String): Outcome
    fun removeDevice(deviceId: String): Outcome
    fun smsText(deviceId: String, choice: String, amount: String): Outcome
    fun totpSecret(deviceId: String): ByteArray?
}

/**
 * The website's Devices pages and their server actions (apps/parent/app/(app)/devices/actions.ts), with the
 * parent's own session. Device secrets are read only to sign a command or make a code, and never stored.
 */
class DevicesRepository(
    private val supabase: Supabase,
    private val cache: JsonCache,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : DevicesSource {
    private val json = Json { ignoreUnknownKeys = true }

    override fun list(): DeviceList {
        val now = nowMs()
        val parts = mutableListOf<Fetched>()
        fun fetch(key: String, path: String) = cache.fetchOrCached(key, now) { supabase.get(path) }.also { parts += it }.body
        val children = json.decodeFromString<List<ChildNameRow>>(fetch("devices_child", "/rest/v1/child?select=id,name&order=created_at"))
        val devices = json.decodeFromString<List<DeviceRow>>(
            fetch("devices_device", "/rest/v1/device?select=id,child_id,platform,model,owner_status,last_seen,battery,protected&order=created_at"),
        )
        val released = json.decodeFromString<List<DeviceIdRow>>(fetch("command_released", "/rest/v1/command?select=device_id&kind=eq.release&status=eq.done"))
        return DeviceList(children, devices, released.map { it.deviceId }.toSet(), parts.minOf { it.fetchedAtMs }, parts.any { it.fromCache })
    }

    /** null when the device is gone (deleted, or not this family's). */
    override fun detail(id: String): DeviceDetail? {
        val now = nowMs()
        val parts = mutableListOf<Fetched>()
        fun fetch(key: String, path: String) = cache.fetchOrCached("device_${id}_$key", now) { supabase.get(path) }.also { parts += it }.body
        val device = json.decodeFromString<List<DeviceRow>>(
            fetch("row", "/rest/v1/device?select=id,child_id,platform,model,owner_status,last_seen,battery,protected&id=eq.$id"),
        ).firstOrNull() ?: return null
        val child = json.decodeFromString<List<ChildNameRow>>(fetch("child", "/rest/v1/child?select=id,name&id=eq.${device.childId}")).firstOrNull()
        val commands = json.decodeFromString<List<CommandRow>>(
            fetch("commands", "/rest/v1/command?select=id,kind,payload,status,created_at&device_id=eq.$id&order=created_at.desc&limit=30"),
        )
        val release = json.decodeFromString<List<IdRow>>(fetch("release", "/rest/v1/command?select=id&device_id=eq.$id&kind=eq.release&status=eq.done&limit=1"))
        val location = json.decodeFromString<List<LocationRow>>(fetch("location", "/rest/v1/device_location?select=lat,lng,accuracy_m,at&device_id=eq.$id")).firstOrNull()
        return DeviceDetail(device, child?.name, commands, release.isNotEmpty(), location, parts.minOf { it.fetchedAtMs }, parts.any { it.fromCache })
    }

    /** Builds, signs (with the device's command_key) and queues one command, with the website's checks and words. */
    override fun sendCommand(deviceId: String, kind: String, input: Map<String, String>): Outcome = writing("Could not send the command. Please try again.") {
        val payload = when (val built = DeviceCommands.buildPayload(kind, input, Instant.ofEpochMilli(nowMs()))) {
            is DeviceCommands.Built.Error -> return@writing Outcome.Failed(built.message)
            is DeviceCommands.Built.Ok -> built.payload
        }
        val device = json.decodeFromString<List<OwnerRow>>(supabase.get("/rest/v1/device?select=owner_status,platform,child_id&id=eq.$deviceId")).firstOrNull()
        if (device == null || device.ownerStatus !in setOf("active", "lost")) return@writing Outcome.Failed("This device cannot receive commands.")
        if (kind == "setup_mode" && (device.platform != "android" || device.ownerStatus != "active")) return@writing Outcome.Failed("Setup mode is only for an Android phone in use.")
        if (kind == "release" && (device.platform != "android" || device.ownerStatus != "active")) return@writing Outcome.Failed("Removing Novrin is only for an Android phone in use.")
        if (kind == "locate" && device.platform != "android") return@writing Outcome.Failed("Locate is only for an Android phone.")
        if (kind == "approve_install" && device.platform != "android") return@writing Outcome.Failed("Allowing an install is only for an Android phone.")
        val secret = json.decodeFromString<List<CommandKeyRow>>(supabase.get("/rest/v1/device_secret?select=command_key&device_id=eq.$deviceId")).firstOrNull()
            ?: return@writing Outcome.Failed("Could not send the command.")
        supabase.post("/rest/v1/command", commandRow(DeviceCommands.byteaToBytes(secret.commandKey), newId(), deviceId, kind, payload).toString(), prefer = "return=minimal")
        Outcome.Done("Sent. The device will act on it when it next connects.")
    }

    /** The full SMS text to send, with the next one-time HOTP code for this device. */
    override fun smsText(deviceId: String, choice: String, amount: String): Outcome = writing("Could not make a code. Please try again.") {
        val body = when (val b = DeviceCommands.smsBody(choice, amount)) {
            is DeviceCommands.Sms.Error -> return@writing Outcome.Failed(b.message)
            is DeviceCommands.Sms.Ok -> b.body
        }
        val counter = supabase.rpc("next_sms_counter", buildJsonObject { put("p_device_id", deviceId) }).trim().toLongOrNull()
            ?: return@writing Outcome.Failed("Could not make a code. Please try again.")
        val secret = json.decodeFromString<List<HotpRow>>(supabase.get("/rest/v1/device_secret?select=hotp_secret&device_id=eq.$deviceId")).firstOrNull()
            ?: return@writing Outcome.Failed("Could not make a code. Please try again.")
        Outcome.Done(DeviceCommands.smsText(body, Codes.hotp(DeviceCommands.byteaToBytes(secret.hotpSecret), counter)))
    }

    /** The device's TOTP secret, read when the parent asks to see the offline code (kept only while it is shown). */
    override fun totpSecret(deviceId: String): ByteArray? =
        json.decodeFromString<List<TotpRow>>(supabase.get("/rest/v1/device_secret?select=totp_secret&device_id=eq.$deviceId")).firstOrNull()
            ?.let { DeviceCommands.byteaToBytes(it.totpSecret) }

    /** Creates a pending device for a child and its one-time 8-digit code (valid 30 minutes). */
    override fun addDevice(child: ChildNameRow, platform: String): CodeOutcome = coding("Could not create a code. Please try again.") {
        if (platform != "android" && platform != "windows") return@coding CodeOutcome.Failed(("Choose Android or Windows."))
        // Re-use, don't pile up: the newest device of this child and type still waiting to be set up gets a fresh code.
        val waiting = json.decodeFromString<List<IdRow>>(
            supabase.get("/rest/v1/device?select=id&child_id=eq.${child.id}&platform=eq.$platform&owner_status=eq.pending&auth_user_id=is.null&order=created_at.desc&limit=1"),
        ).firstOrNull()
        if (waiting != null) {
            val renewed = try {
                json.decodeFromString<List<NewCodeRow>>(supabase.rpc("renew_enrolment_code", buildJsonObject { put("p_device_id", waiting.id) })).firstOrNull()
            } catch (e: HttpException) {
                // The waiting device was linked (or removed) between the lookup and now: make a new device and code instead.
                if (DeviceErrors.plain(e, "") != DeviceErrors.ALREADY_LINKED) throw e
                null
            }
            if (renewed != null) return@coding CodeOutcome.Ok(EnrolCode(waiting.id, platform, child.name, renewed.code, renewed.expiresAt))
        }
        val row = json.decodeFromString<List<NewCodeRow>>(
            supabase.rpc("create_enrolment_code", buildJsonObject { put("p_child_id", child.id); put("p_platform", platform) }),
        ).firstOrNull() ?: return@coding CodeOutcome.Failed(("Could not create a code. Please try again."))
        CodeOutcome.Ok(EnrolCode(row.deviceId!!, platform, child.name, row.code, row.expiresAt))
    }

    /** A fresh code for a device still waiting to be set up (replaces the old code). */
    override fun renewCode(device: DeviceRow, childName: String?): CodeOutcome = coding("Could not create a code. The device may already be set up.") {
        val row = json.decodeFromString<List<NewCodeRow>>(supabase.rpc("renew_enrolment_code", buildJsonObject { put("p_device_id", device.id) })).firstOrNull()
            ?: return@coding CodeOutcome.Failed(("Could not create a code. The device may already be set up."))
        CodeOutcome.Ok(EnrolCode(device.id, device.platform, childName, row.code, row.expiresAt))
    }

    /** Deletes a device that was added but never set up. Only a pending device: the filter is on the server too. */
    override fun deletePending(device: DeviceRow): Outcome {
        val failed = "Could not delete the device. It may already be set up, or gone."
        if (device.ownerStatus != "pending") return Outcome.Failed(failed)
        return writing(failed) {
            val gone = json.decodeFromString<List<IdRow>>(supabase.delete("/rest/v1/device?id=eq.${device.id}&owner_status=eq.pending&select=id", prefer = "return=representation"))
            if (gone.isEmpty()) Outcome.Failed(failed) else Outcome.Done()
        }
    }

    /** Marks a device lost or retired. */
    override fun setOwnerStatus(deviceId: String, status: String): Outcome = writing("Could not change the device.") {
        if (status != "lost" && status != "retired") return@writing Outcome.Failed("Could not change the device.")
        val changed = json.decodeFromString<List<IdRow>>(
            supabase.patch("/rest/v1/device?id=eq.$deviceId&owner_status=neq.retired&select=id", buildJsonObject { put("owner_status", status) }.toString(), prefer = "return=representation"),
        )
        if (changed.isEmpty()) Outcome.Failed("Could not change the device.") else Outcome.Done()
    }

    /** Removes a device from the family (any status). */
    override fun removeDevice(deviceId: String): Outcome = writing("Could not remove the device. It may already be gone.") {
        val gone = json.decodeFromString<List<IdRow>>(supabase.delete("/rest/v1/device?id=eq.$deviceId&select=id", prefer = "return=representation"))
        if (gone.isEmpty()) Outcome.Failed("Could not remove the device. It may already be gone.") else Outcome.Done()
    }

    /** Runs a write; an unreachable server is said plainly, a refusal the server explains in [DeviceErrors]' words, else in [failed]'s. A lost session is rethrown. */
    private inline fun <T> guarded(failed: String, fail: (String) -> T, block: () -> T): T = try {
        block()
    } catch (e: SignedOutException) {
        throw e
    } catch (e: HttpException) {
        fail(DeviceErrors.plain(e, failed))
    } catch (_: IOException) {
        fail(SignIn.OFFLINE)
    } catch (_: IllegalArgumentException) {
        fail(failed)
    }

    private inline fun writing(failed: String, block: () -> Outcome): Outcome = guarded(failed, Outcome::Failed, block)

    private inline fun coding(failed: String, block: () -> CodeOutcome): CodeOutcome = guarded(failed, CodeOutcome::Failed, block)

    companion object {
        /** The command row to insert, signed as DEVICE_SYNC.md section 4 says, with the shared rules module. */
        fun commandRow(key: ByteArray, id: String, deviceId: String, kind: String, payload: Map<String, Any>): JsonObject {
            val signature = Commands.sign(key, SignedCommand(id, deviceId, kind, payload, signature = ""))
            return buildJsonObject {
                put("id", id)
                put("device_id", deviceId)
                put("kind", kind)
                put("payload", JsonObject(payload.mapValues { (_, v) -> toJson(v) }))
                put("signature", signature)
            }
        }

        private fun toJson(v: Any): JsonElement = when (v) {
            is String -> JsonPrimitive(v)
            is Boolean -> JsonPrimitive(v)
            is Int -> JsonPrimitive(v)
            is Long -> JsonPrimitive(v)
            else -> throw IllegalArgumentException("payload values are strings, integers or booleans")
        }

        /** The offline unlock code at [nowMs] and the milliseconds until it changes. */
        fun offlineCode(secret: ByteArray, nowMs: Long): Pair<String, Long> {
            val now = nowMs / 1000
            return Codes.totp(secret, now) to ((now / 30) + 1) * 30_000 - nowMs
        }
    }
}
