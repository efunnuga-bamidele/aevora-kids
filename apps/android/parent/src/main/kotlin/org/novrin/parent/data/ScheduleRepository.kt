package org.novrin.parent.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.novrin.parent.domain.ScheduleRules

@Serializable private data class RuleSetRow(
    val modes: JsonElement? = null,
    @SerialName("app_categories") val appCategories: JsonElement? = null,
    @SerialName("daily_caps") val dailyCaps: JsonElement? = null,
)
@Serializable private data class DeviceAppRow(val `package`: String, val label: String = "", val system: Boolean = false)
@Serializable private data class DeviceIdOnly(val id: String)

/** What the Schedule screen reads and writes; [ScheduleRepository] in the app, a fake in the screen's tests. */
interface ScheduleSource {
    fun children(): List<ChildNameRow>
    /** The child's rule_set columns as ScheduleRules reads them (all null when the child has no row yet). */
    fun stored(childId: String): ScheduleRules.Stored
    /** The apps the child's devices report (device_app rows of every device of the child). */
    fun apps(childId: String): List<ScheduleRules.Reported>
    /** Writes one rule_set column for the child (creating the row if needed); the other columns are left as they are. */
    fun upsert(childId: String, column: String, value: JsonObject)
    /** Sends [kind] to each of the child's devices in use; true when every one was queued (or there are none). Never throws. */
    fun issueToActiveDevices(childId: String, kind: String = "apply_rules"): Boolean
}

/** What the Phone controls screen reads and writes; [ScheduleRepository] in the app, a fake in the screen's tests. */
interface ControlsSource {
    fun children(): List<ChildNameRow>
    /** The child's rule_set.device_controls as stored ({} when there is no row or it is not an object). */
    fun deviceControls(childId: String): JsonObject
    fun apps(childId: String): List<ScheduleRules.Reported>
    fun upsert(childId: String, column: String, value: JsonObject)
    fun issueToActiveDevices(childId: String, kind: String): Boolean
}

@Serializable private data class ControlsRow(@SerialName("device_controls") val deviceControls: JsonElement? = null)

/**
 * The website's Schedule page reads and its save (apps/parent/app/(app)/schedule/actions.ts): one rule_set column
 * upserted on child_id, then apply_rules to every active device of the child so the phones re-sync.
 */
class ScheduleRepository(private val supabase: Supabase, private val devices: DevicesSource) : ScheduleSource, ControlsSource {
    private val json = Json { ignoreUnknownKeys = true }

    override fun children(): List<ChildNameRow> =
        json.decodeFromString(supabase.get("/rest/v1/child?select=id,name&order=created_at"))

    override fun stored(childId: String): ScheduleRules.Stored {
        val row = json.decodeFromString<List<RuleSetRow>>(
            supabase.get("/rest/v1/rule_set?select=modes,app_categories,daily_caps&child_id=eq.$childId"),
        ).firstOrNull() ?: return ScheduleRules.Stored()
        return ScheduleRules.Stored(row.modes, row.appCategories, row.dailyCaps)
    }

    override fun deviceControls(childId: String): JsonObject = json.decodeFromString<List<ControlsRow>>(
        supabase.get("/rest/v1/rule_set?select=device_controls&child_id=eq.$childId"),
    ).firstOrNull()?.deviceControls as? JsonObject ?: JsonObject(emptyMap())

    override fun apps(childId: String): List<ScheduleRules.Reported> {
        val ids = json.decodeFromString<List<DeviceIdOnly>>(supabase.get("/rest/v1/device?select=id&child_id=eq.$childId")).map { it.id }
        if (ids.isEmpty()) return emptyList()
        val rows = json.decodeFromString<List<DeviceAppRow>>(
            supabase.get("/rest/v1/device_app?select=package,label,system&device_id=in.(${ids.joinToString(",")})"),
        )
        return rows.map { ScheduleRules.Reported(it.`package`, it.label, it.system) }
    }

    override fun upsert(childId: String, column: String, value: JsonObject) {
        require(column in setOf("modes", "app_categories", "daily_caps", "device_controls")) { "not a rule_set column: $column" }
        val body = JsonObject(linkedMapOf("child_id" to JsonPrimitive(childId), column to value))
        supabase.post("/rest/v1/rule_set?on_conflict=child_id", body.toString(), prefer = "resolution=merge-duplicates,return=minimal")
    }

    override fun issueToActiveDevices(childId: String, kind: String): Boolean = try {
        val ids = json.decodeFromString<List<DeviceIdOnly>>(
            supabase.get("/rest/v1/device?select=id&child_id=eq.$childId&owner_status=eq.active"),
        )
        // Every device is tried even after one fails, so as many phones as possible hear of the change now.
        ids.map { devices.sendCommand(it.id, kind) is Outcome.Done }.all { it }
    } catch (_: Exception) {
        false
    }
}
