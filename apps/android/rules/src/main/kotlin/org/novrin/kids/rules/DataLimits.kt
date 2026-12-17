package org.novrin.kids.rules

import java.time.LocalDate

/** One `data_rule` row. Only the fields its [kind] uses are set. MB means 1,000,000 bytes. */
data class DataRule(
    val kind: Kind,
    val app: String? = null,
    val limitMb: Double? = null,
    val weekday: Int? = null,
    val onDate: String? = null,
    val windowFrom: String? = null,
    val windowTo: String? = null,
) {
    enum class Kind(val wire: String) {
        STRICT_ALLOW("strict_allow"), DAILY("daily"), WEEKDAY("weekday"), DATE("date"),
        PER_APP("per_app"), WEEKLY("weekly"), MONTHLY("monthly"), WINDOW("window");

        companion object {
            fun fromWire(s: String): Kind = entries.first { it.wire == s }
        }
    }
}

/**
 * Inputs for one decision. [date] is YYYY-MM-DD and [time] HH:MM, local Africa/Lagos time.
 * [todayByAppMb] lists counted apps only; today's total is their sum. Week and month totals include today.
 */
data class DataInput(
    val rules: List<DataRule>,
    val app: String,
    val date: String,
    val time: String,
    val strict: Boolean = true,
    val dataOff: Boolean = false,
    val bonusTodayMb: Double = 0.0,
    val todayByAppMb: Map<String, Double> = emptyMap(),
    val weekTotalMb: Double? = null,
    val monthTotalMb: Double? = null,
)

data class DataDecision(val decision: Decision, val reason: Reason, val remainingMb: Double?) {
    enum class Decision(val wire: String) { ALLOW("allow"), BLOCK("block") }
    enum class Reason(val wire: String) {
        ALWAYS_ALLOWED("always_allowed"), DATA_OFF("data_off"), STRICT_NOT_ALLOWED("strict_not_allowed"),
        OUTSIDE_WINDOW("outside_window"), PER_APP_LIMIT("per_app_limit"), DAILY_LIMIT("daily_limit"),
        WEEKLY_LIMIT("weekly_limit"), MONTHLY_LIMIT("monthly_limit"), WITHIN_LIMITS("within_limits"),
    }
}

/** SHARED_RULES.md section 3.3. The first rule that blocks wins. */
object DataLimits {
    val ALWAYS_ALLOWED = setOf("novrin", "whatsapp_approved", "calls_sms")

    /** Monday = 1 ... Sunday = 7. */
    fun isoWeekday(date: String): Int = LocalDate.parse(date).dayOfWeek.value

    fun decide(input: DataInput): DataDecision {
        val app = input.app
        if (app in ALWAYS_ALLOWED) return allow(DataDecision.Reason.ALWAYS_ALLOWED, null)
        if (input.dataOff) return block(DataDecision.Reason.DATA_OFF)
        fun of(k: DataRule.Kind) = input.rules.filter { it.kind == k }

        if (input.strict && of(DataRule.Kind.STRICT_ALLOW).none { it.app == app }) {
            return block(DataDecision.Reason.STRICT_NOT_ALLOWED)
        }
        val windows = of(DataRule.Kind.WINDOW)
        if (windows.isNotEmpty() && windows.none { input.time >= it.windowFrom!! && input.time < it.windowTo!! }) {
            return block(DataDecision.Reason.OUTSIDE_WINDOW)
        }

        val byApp = input.todayByAppMb
        val todayTotal = byApp.values.sum()
        val remaining = mutableListOf<Double>()

        of(DataRule.Kind.PER_APP).firstOrNull { it.app == app }?.let { r ->
            val used = byApp[app] ?: 0.0
            if (used >= r.limitMb!!) return block(DataDecision.Reason.PER_APP_LIMIT)
            remaining += r.limitMb - used
        }

        todayLimitMb(input)?.let { limit ->
            if (todayTotal >= limit) return block(DataDecision.Reason.DAILY_LIMIT)
            remaining += limit - todayTotal
        }

        for ((kind, total, reason) in listOf(
            Triple(DataRule.Kind.WEEKLY, input.weekTotalMb, DataDecision.Reason.WEEKLY_LIMIT),
            Triple(DataRule.Kind.MONTHLY, input.monthTotalMb, DataDecision.Reason.MONTHLY_LIMIT),
        )) {
            val r = of(kind).firstOrNull() ?: continue
            val t = total ?: 0.0
            if (t >= r.limitMb!!) return block(reason)
            remaining += r.limitMb - t
        }

        return allow(DataDecision.Reason.WITHIN_LIMITS, remaining.minOrNull())
    }

    /**
     * Today's limit (step 5): the first that exists of the `date` rule for today, the `weekday` rule for today's
     * weekday and the `daily` rule, plus today's bonus. Null when none exists.
     */
    fun todayLimitMb(input: DataInput): Double? {
        val dayRule = input.rules.firstOrNull { it.kind == DataRule.Kind.DATE && it.onDate == input.date }
            ?: input.rules.firstOrNull { it.kind == DataRule.Kind.WEEKDAY && it.weekday == isoWeekday(input.date) }
            ?: input.rules.firstOrNull { it.kind == DataRule.Kind.DAILY }
            ?: return null
        return dayRule.limitMb!! + input.bonusTodayMb
    }

    private fun allow(reason: DataDecision.Reason, remainingMb: Double?) =
        DataDecision(DataDecision.Decision.ALLOW, reason, remainingMb)

    private fun block(reason: DataDecision.Reason) = DataDecision(DataDecision.Decision.BLOCK, reason, 0.0)
}
