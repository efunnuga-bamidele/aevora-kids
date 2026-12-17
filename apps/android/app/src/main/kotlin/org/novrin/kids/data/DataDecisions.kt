package org.novrin.kids.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.novrin.kids.rules.DataDecision
import org.novrin.kids.rules.DataInput
import org.novrin.kids.rules.DataLimits
import org.novrin.kids.rules.DataRule
import org.novrin.kids.rules.DataWarning
import org.novrin.kids.rules.DataWarnings
import org.novrin.kids.store.Settings
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Mobile data limits on this phone (SHARED_RULES.md section 3): the shared decision ([DataLimits]) fed with the cached
 * `data_rule` rows and the state the DATA commands set ([Settings.dataOff], [Settings.dataBonusMb]).
 *
 * Apps are package names, as are the `app` values of `strict_allow` and `per_app` rules. This app's own package is the
 * rules' always-allowed `novrin`. Usage is mobile-data bytes; the week and month totals include today and, like today's
 * per-app usage, must leave out the always-allowed apps.
 *
 * Strict mode is on when the child has at least one `strict_allow` rule (SHARED_RULES.md 3.3 step 2); [strict] overrides
 * that, for the shared vectors.
 */
class DataDecisions(private val settings: Settings, private val strict: Boolean? = null) {

    /** The decision for one [app] at [nowMillis]; its `remainingMb` is what is left before the tightest limit. */
    fun decide(app: String, todayBytesByApp: Map<String, Long>, weekBytes: Long, monthBytes: Long, nowMillis: Long): DataDecision =
        DataLimits.decide(input(todayBytesByApp, weekBytes, monthBytes, nowMillis).copy(app = ruleName(app)))

    /** Which of [candidates] are blocked on mobile data at [nowMillis], each with the reason. Allowed ones are absent. */
    fun blockedApps(
        candidates: Collection<String>,
        todayBytesByApp: Map<String, Long>,
        weekBytes: Long,
        monthBytes: Long,
        nowMillis: Long,
    ): Map<String, DataDecision.Reason> {
        val base = input(todayBytesByApp, weekBytes, monthBytes, nowMillis)
        return candidates.associateWith { DataLimits.decide(base.copy(app = ruleName(it))) }
            .filterValues { it.decision == DataDecision.Decision.BLOCK }
            .mapValues { it.value.reason }
    }

    /**
     * The mobile-data warnings due at [nowMillis] (SHARED_RULES.md 3.4), each given once per period: the ones given
     * are kept in [Settings.dataWarningsGiven].
     */
    fun warnings(todayBytesByApp: Map<String, Long>, weekBytes: Long, monthBytes: Long, nowMillis: Long): List<DataWarning> {
        val check = DataWarnings.check(input(todayBytesByApp, weekBytes, monthBytes, nowMillis), settings.dataWarningsGiven)
        if (check.given != settings.dataWarningsGiven) settings.dataWarningsGiven = check.given
        return check.warnings
    }

    /**
     * Takes [warnings] back out of the given ones, for when they could not be shown (notifications off): they are due
     * again at the next check in the same period.
     */
    fun unmarkWarnings(warnings: List<DataWarning>, nowMillis: Long) {
        if (warnings.isEmpty()) return
        val date = lagosDate(nowMillis).toString()
        settings.dataWarningsGiven = settings.dataWarningsGiven - warnings.map { DataWarnings.key(it, date) }.toSet()
    }

    private fun input(todayBytesByApp: Map<String, Long>, weekBytes: Long, monthBytes: Long, nowMillis: Long): DataInput {
        val local = Instant.ofEpochMilli(nowMillis).atZone(LAGOS)
        val date = local.toLocalDate()
        val rules = parseRules(settings.cachedRules("data_rule"))
        return DataInput(
            rules = rules,
            app = "",
            date = date.toString(),
            time = local.format(HH_MM),
            strict = strict ?: rules.any { it.kind == DataRule.Kind.STRICT_ALLOW },
            dataOff = settings.dataOff,
            bonusTodayMb = settings.dataBonusMb(date).toDouble(),
            todayByAppMb = todayBytesByApp.filterKeys { it != OWN_PACKAGE }.mapValues { it.value / BYTES_PER_MB },
            weekTotalMb = weekBytes / BYTES_PER_MB,
            monthTotalMb = monthBytes / BYTES_PER_MB,
        )
    }

    private fun ruleName(app: String) = if (app == OWN_PACKAGE) "novrin" else app

    companion object {
        /** SHARED_RULES.md: dates and times are Africa/Lagos. */
        val LAGOS: ZoneId = ZoneId.of("Africa/Lagos")

        /** This app, always allowed and never counted. */
        const val OWN_PACKAGE = "org.novrin.kids"

        private const val BYTES_PER_MB = 1_000_000.0
        private val HH_MM = DateTimeFormatter.ofPattern("HH:mm")

        /** Today's date in Lagos at [nowMillis]: the date a `DATA +N` bonus belongs to. */
        fun lagosDate(nowMillis: Long): LocalDate = Instant.ofEpochMilli(nowMillis).atZone(LAGOS).toLocalDate()

        /**
         * The mobile-network rules from the cached `data_rule` JSON (rows as the server returns them). Absent or
         * malformed JSON gives no rules, so strict mode is off (DATA OFF still blocks). Wi-Fi rows and
         * rows of an unknown kind are left out. As in the Windows reference, a missing `limit_mb` counts as 0 and a
         * `window` row without both times is ignored.
         */
        fun parseRules(json: String?): List<DataRule> {
            if (json == null) return emptyList()
            val rows = try {
                Json.parseToJsonElement(json).jsonArray.map { it.jsonObject }
            } catch (e: IllegalArgumentException) { // kotlinx's parse errors and a non-array or non-object element
                return emptyList()
            }
            return rows.mapNotNull(::rule)
        }

        private fun rule(o: JsonObject): DataRule? {
            val network = o.str("network")
            if (network != null && network != "mobile") return null
            val kind = DataRule.Kind.entries.firstOrNull { it.wire == o.str("kind") } ?: return null
            val window = o["time_window"] as? JsonObject
            if (kind == DataRule.Kind.WINDOW && (window?.str("from") == null || window.str("to") == null)) return null
            val limited = kind != DataRule.Kind.WINDOW && kind != DataRule.Kind.STRICT_ALLOW
            return DataRule(
                kind = kind,
                app = o.str("app"),
                limitMb = if (limited) o.prim("limit_mb")?.doubleOrNull ?: 0.0 else null,
                weekday = o.prim("weekday")?.intOrNull,
                onDate = o.str("on_date"),
                windowFrom = window?.str("from"),
                windowTo = window?.str("to"),
            )
        }

        private fun JsonObject.prim(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it is JsonNull }

        private fun JsonObject.str(key: String): String? = prim(key)?.takeIf { it.isString }?.content
    }
}
