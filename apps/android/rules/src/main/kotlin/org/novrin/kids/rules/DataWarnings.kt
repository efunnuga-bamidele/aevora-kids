package org.novrin.kids.rules

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** One warning to show the child (SHARED_RULES.md 3.4). [app] is set for [Kind.PER_APP_LIMIT] only. */
data class DataWarning(val kind: Kind, val usedMb: Double, val limitMb: Double, val app: String? = null) {
    enum class Kind(val wire: String) {
        /** `warn_80`: today's total reached 80% of today's limit. */
        WARN_80("warn_80"),

        /** `limit_reached` for the steps 4–6 rules. */
        PER_APP_LIMIT("per_app_limit"), DAILY_LIMIT("daily_limit"), WEEKLY_LIMIT("weekly_limit"), MONTHLY_LIMIT("monthly_limit"),
    }
}

/** The warnings due now, and the keys of every warning given in the current periods (to keep for the next check). */
data class DataWarningCheck(val warnings: List<DataWarning>, val given: Set<String>)

/**
 * SHARED_RULES.md 3.4: `warn_80` once per day, `limit_reached` once per rule per period (per-app and today's limit per
 * day, weekly per Monday–Sunday week, monthly per calendar month). Uses the same [DataInput] as [DataLimits.decide]; its
 * `app`, `time` and `strict` are not used.
 *
 * - A threshold is reached at or above it (40 of 50 MB is 80%). Today's limit includes today's bonus.
 * - A rule with a limit of 0 MB gives no warning: no data is allowed, nothing was used up.
 * - When today's limit is reached, the 80% warning is not given any more that day: the "used up" one says it all.
 * - Once given, a warning is not given again in its period, even if a bonus lifts the limit and it is reached again.
 * - While data is switched off (DATA OFF) nothing is given.
 */
object DataWarnings {

    /** [given] holds the keys from the last check; keys of past periods are dropped. */
    fun check(input: DataInput, given: Set<String>): DataWarningCheck {
        val periods = periods(input.date)
        val kept = given.filterTo(mutableSetOf()) { key ->
            val kind = key.substringBefore('|')
            val period = periods[kind] ?: return@filterTo false
            key.substringAfter('|', "").substringBefore('|') == period
        }
        if (input.dataOff) return DataWarningCheck(emptyList(), kept)

        val out = mutableListOf<DataWarning>()
        fun give(w: DataWarning) {
            if (kept.add(key(w, periods))) out += w
        }

        val byApp = input.todayByAppMb
        val todayTotal = byApp.values.sum()
        val rules = input.rules

        rules.filter { it.kind == DataRule.Kind.PER_APP && it.app != null }.distinctBy { it.app }.forEach { r ->
            val used = byApp[r.app] ?: 0.0
            if (r.limitMb!! > 0.0 && used >= r.limitMb) give(DataWarning(DataWarning.Kind.PER_APP_LIMIT, used, r.limitMb, r.app))
        }

        DataLimits.todayLimitMb(input)?.takeIf { it > 0.0 }?.let { limit ->
            if (todayTotal >= limit) {
                kept += "${DataWarning.Kind.WARN_80.wire}|${input.date}" // no 80% warning after "used up"
                give(DataWarning(DataWarning.Kind.DAILY_LIMIT, todayTotal, limit))
            } else if (todayTotal * 5 >= limit * 4) {
                give(DataWarning(DataWarning.Kind.WARN_80, todayTotal, limit))
            }
        }

        for ((kind, total, warning) in listOf(
            Triple(DataRule.Kind.WEEKLY, input.weekTotalMb, DataWarning.Kind.WEEKLY_LIMIT),
            Triple(DataRule.Kind.MONTHLY, input.monthTotalMb, DataWarning.Kind.MONTHLY_LIMIT),
        )) {
            val r = rules.firstOrNull { it.kind == kind } ?: continue
            val t = total ?: 0.0
            if (r.limitMb!! > 0.0 && t >= r.limitMb) give(DataWarning(warning, t, r.limitMb))
        }
        return DataWarningCheck(out, kept)
    }

    /** The key under which [w] is recorded as given, for the day [date] (YYYY-MM-DD). */
    fun key(w: DataWarning, date: String): String = key(w, periods(date))

    private fun key(w: DataWarning, periods: Map<String, String>): String =
        listOfNotNull(w.kind.wire, periods.getValue(w.kind.wire), w.app).joinToString("|")

    /** The period each kind of warning is given once in, by wire name, for [date] (YYYY-MM-DD). */
    private fun periods(date: String): Map<String, String> {
        val d = LocalDate.parse(date)
        return mapOf(
            DataWarning.Kind.WARN_80.wire to date,
            DataWarning.Kind.PER_APP_LIMIT.wire to date,
            DataWarning.Kind.DAILY_LIMIT.wire to date,
            DataWarning.Kind.WEEKLY_LIMIT.wire to d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toString(),
            DataWarning.Kind.MONTHLY_LIMIT.wire to date.substring(0, 7),
        )
    }
}
