package org.novrin.parent.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.novrin.parent.domain.DataRules
import org.novrin.parent.domain.ScheduleRules
import java.io.IOException

@Serializable private data class DataRuleRow(
    val id: String,
    val kind: String,
    val network: String = "mobile",
    val app: String? = null,
    @SerialName("on_date") val onDate: String? = null,
    val weekday: Int? = null,
    @SerialName("limit_mb") val limitMb: Int? = null,
    @SerialName("time_window") val timeWindow: JsonElement? = null,
) {
    fun stored(): DataRules.StoredRule {
        val w = timeWindow as? JsonObject
        val from = (w?.get("from") as? JsonPrimitive)?.takeIf { it.isString }?.content
        val to = (w?.get("to") as? JsonPrimitive)?.takeIf { it.isString }?.content
        val window = if (from != null && to != null) DataRules.TimeWindow(from, to) else null
        return DataRules.StoredRule(id, DataRules.Rule(kind, network, app, onDate, weekday, limitMb, window))
    }
}
@Serializable private data class DataUsageRow(val app: String, val bytes: Long, @SerialName("device_id") val deviceId: String = "")

/** What the Data limits screen reads and writes; [DataRepository] in the app, a fake in the screen's tests. */
interface DataSource {
    fun children(): List<ChildNameRow>
    /** The child's data_rule rows on [network] ("mobile" or "wifi"). */
    fun rules(childId: String, network: String): List<DataRules.StoredRule>
    /** The child's data_usage rows on [network] from [fromDay] to [toDay] (YYYY-MM-DD, both included), every device of the child. */
    fun usage(childId: String, network: String, fromDay: String, toDay: String): List<DataRules.Usage>
    /** The apps the child's devices report (device_app rows of every device of the child). */
    fun apps(childId: String): List<ScheduleRules.Reported>
    /**
     * Saves one checked rule as DataRules.planSave says, against the child's rules of that kind read now, then sends
     * apply_rules. True when every active device was told. A failed write throws, and nothing is sent.
     */
    fun save(childId: String, rule: DataRules.Rule): Boolean
    /** Deletes one of the child's rules, then sends apply_rules. True when every active device was told. A failed delete throws. */
    fun remove(childId: String, ruleId: String): Boolean
    /** Sends [kind] to each of the child's devices in use; true when every one was queued (or there are none). Never throws. */
    fun issueToActiveDevices(childId: String, kind: String = "apply_rules"): Boolean
}

/**
 * The website's Data limits page reads and its actions (apps/parent/app/(app)/data/actions.ts: saveDataRule,
 * removeDataRule): data_rule rows written or deleted for one child, then apply_rules to the child's active devices.
 */
class DataRepository(private val supabase: Supabase, private val schedule: ScheduleRepository) : DataSource {
    private val json = Json { ignoreUnknownKeys = true }
    private val columns = "id,kind,network,app,on_date,weekday,limit_mb,time_window"

    override fun children(): List<ChildNameRow> = schedule.children()

    override fun rules(childId: String, network: String): List<DataRules.StoredRule> =
        json.decodeFromString<List<DataRuleRow>>(supabase.get("/rest/v1/data_rule?select=$columns&child_id=eq.$childId&network=eq.$network"))
            .map { it.stored() }

    override fun usage(childId: String, network: String, fromDay: String, toDay: String): List<DataRules.Usage> =
        json.decodeFromString<List<DataUsageRow>>(
            supabase.get("/rest/v1/data_usage?select=app,bytes,device_id&child_id=eq.$childId&network=eq.$network&day=gte.$fromDay&day=lte.$toDay"),
        ).map { DataRules.Usage(it.app, it.bytes, it.deviceId) }

    override fun apps(childId: String): List<ScheduleRules.Reported> = schedule.apps(childId)

    override fun save(childId: String, rule: DataRules.Rule): Boolean {
        val existing = json.decodeFromString<List<DataRuleRow>>(
            supabase.get("/rest/v1/data_rule?select=$columns&child_id=eq.$childId&kind=eq.${rule.kind}"),
        ).map { it.stored() }
        val plan = DataRules.planSave(existing, rule)
        if (plan.updateId != null) supabase.patch("/rest/v1/data_rule?id=eq.${plan.updateId}&child_id=eq.$childId", body(rule).toString())
        else supabase.post("/rest/v1/data_rule", JsonObject(mapOf("child_id" to JsonPrimitive(childId)) + body(rule)).toString(), prefer = "return=minimal")
        if (plan.deleteIds.isNotEmpty()) {
            // The rule is saved; leftover duplicates that fail to go are cleared on the next save, as on the website.
            try {
                supabase.delete("/rest/v1/data_rule?id=in.(${plan.deleteIds.joinToString(",")})&child_id=eq.$childId")
            } catch (_: HttpException) {
            } catch (_: IOException) {
            }
        }
        return issueToActiveDevices(childId)
    }

    override fun remove(childId: String, ruleId: String): Boolean {
        supabase.delete("/rest/v1/data_rule?id=eq.$ruleId&child_id=eq.$childId")
        return issueToActiveDevices(childId)
    }

    override fun issueToActiveDevices(childId: String, kind: String): Boolean = schedule.issueToActiveDevices(childId, kind)

    /** Every value column, the unused ones null, so an update clears what the kind does not use. */
    private fun body(r: DataRules.Rule): JsonObject = buildJsonObject {
        put("kind", r.kind)
        put("network", r.network)
        put("app", r.app)
        put("on_date", r.onDate)
        put("weekday", r.weekday)
        put("limit_mb", r.limitMb)
        put("time_window", r.timeWindow?.let { buildJsonObject { put("from", it.from); put("to", it.to) } } ?: JsonNull)
    }
}
