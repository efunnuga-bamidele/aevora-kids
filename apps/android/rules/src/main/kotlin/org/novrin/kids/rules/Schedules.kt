package org.novrin.kids.rules

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** Slot kinds and modes, highest precedence first (SHARED_RULES.md section 4.2). */
enum class ScheduleMode(val wire: String) {
    BEDTIME("bedtime"), QUIET("quiet"), SCHOOL("school"), HOMEWORK("homework"), FREE("free");

    companion object {
        fun fromWire(s: String?): ScheduleMode? = entries.firstOrNull { it.wire == s }
    }
}

enum class AppCategory(val wire: String) {
    ALWAYS("always"), STUDY("study"), FUN("fun"), BLOCKED("blocked");

    companion object {
        fun fromWire(s: String?): AppCategory? = entries.firstOrNull { it.wire == s }
    }
}

/** One valid `modes.slots` entry. [days] are 1 (Monday) to 7 on which the slot starts; [to] before [from] runs past midnight. */
data class ScheduleSlot(val kind: ScheduleMode, val days: Set<Int>, val from: LocalTime, val to: LocalTime)

/** The schedule part of a `rule_set` row, as read by [Schedules.parse]. A null cap means no fun limit on that kind of day. */
data class ScheduleRuleSet(
    val slots: List<ScheduleSlot> = emptyList(),
    val appCategories: Map<String, AppCategory> = emptyMap(),
    val funSchoolDay: Int? = null,
    val funWeekend: Int? = null,
)

/** Device state the commands set. [bedtimeUntil] is local Africa/Lagos time. Bonus and usage are for today. */
data class ScheduleState(
    val locked: Boolean = false,
    val bedtimeUntil: LocalDateTime? = null,
    val bonusMinutesToday: Int = 0,
    val funMinutesUsedToday: Int = 0,
)

/** [reason] is null when allowed. [funMinutesLeft] is null when today has no fun cap. [modeEndsAt] is null for free with no slot. */
data class ScheduleDecision(
    val decision: Decision,
    val reason: Reason?,
    val mode: ScheduleMode,
    val funMinutesLeft: Int?,
    val modeEndsAt: LocalDateTime?,
) {
    enum class Decision(val wire: String) { ALLOW("allow"), BLOCK("block") }
    enum class Reason(val wire: String) {
        LOCKED("locked"), BEDTIME("bedtime"), BLOCKED("blocked"), QUIET("quiet"), SCHOOL("school"),
        HOMEWORK("homework"), FUN_TIME_USED("fun_time_used"),
    }
}

/** SHARED_RULES.md section 4. All times are local Africa/Lagos (no daylight saving), so plain [LocalDateTime] arithmetic. */
object Schedules {
    private val HH_MM = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")

    /**
     * Tolerant read of a `rule_set` row (`modes.slots`, `app_categories`, `daily_caps`); unreadable JSON gives no slots, no
     * categories and no caps. Invalid slots are ignored (days entries that are not 1-7 are dropped; a slot with none left is
     * invalid; from equal to to is invalid), unknown categories are ignored (the app is then fun), and a cap that is missing
     * or not a whole number 0-1440 is null (no fun limit).
     */
    fun parse(ruleSetRow: String): ScheduleRuleSet {
        val row = runCatching { Json.parseToJsonElement(ruleSetRow) }.getOrNull() as? JsonObject ?: return ScheduleRuleSet()
        val slots = ((row["modes"] as? JsonObject)?.get("slots") as? JsonArray).orEmpty().mapNotNull { e ->
            val s = e as? JsonObject ?: return@mapNotNull null
            val kind = ScheduleMode.fromWire(s.string("kind")) ?: return@mapNotNull null
            val days = (s["days"] as? JsonArray).orEmpty().mapNotNull { it.wholeIn(1, 7) }.toSet()
            val from = s.string("from")?.takeIf { HH_MM.matches(it) } ?: return@mapNotNull null
            val to = s.string("to")?.takeIf { HH_MM.matches(it) } ?: return@mapNotNull null
            if (days.isEmpty() || from == to) null else ScheduleSlot(kind, days, LocalTime.parse(from), LocalTime.parse(to))
        }
        val categories = (row["app_categories"] as? JsonObject).orEmpty()
            .mapNotNull { (app, c) -> AppCategory.fromWire((c as? JsonPrimitive)?.takeIf { it.isString }?.content)?.let { app to it } }
            .toMap()
        val caps = row["daily_caps"] as? JsonObject
        return ScheduleRuleSet(
            slots = slots,
            appCategories = categories,
            funSchoolDay = caps?.get("fun_school_day")?.wholeIn(0, 1440),
            funWeekend = caps?.get("fun_weekend")?.wholeIn(0, 1440),
        )
    }

    private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** A JSON number with a whole value in [lo]..[hi], else null. */
    private fun JsonElement.wholeIn(lo: Int, hi: Int): Int? {
        val p = this as? JsonPrimitive ?: return null
        if (p.isString) return null
        val d = p.doubleOrNull ?: return null
        return if (d % 1.0 == 0.0 && d >= lo && d <= hi) d.toInt() else null
    }

    private data class Run(val kind: ScheduleMode, val start: LocalDateTime, val end: LocalDateTime)

    /** The slot's runs that start yesterday, today or tomorrow. */
    private fun runs(slot: ScheduleSlot, now: LocalDateTime): List<Run> =
        (-1L..1L).map { now.toLocalDate().plusDays(it) }
            .filter { it.dayOfWeek.value in slot.days }
            .map { day ->
                val end = day.atTime(slot.to).let { if (slot.to <= slot.from) it.plusDays(1) else it }
                Run(slot.kind, day.atTime(slot.from), end)
            }

    /** Section 4.2: the mode at [now] and when its slot ends (the latest end if several slots of that kind cover now). */
    fun modeAt(slots: List<ScheduleSlot>, now: LocalDateTime): Pair<ScheduleMode, LocalDateTime?> {
        val covering = slots.flatMap { runs(it, now) }.filter { it.start <= now && now < it.end }
        val mode = covering.minOfOrNull { it.kind } ?: return ScheduleMode.FREE to null
        return mode to covering.filter { it.kind == mode }.maxOf { it.end }
    }

    /** Today's fun allowance: the school-day or weekend cap for [date] plus today's bonus, or null if that day has no cap. */
    fun funAllowance(rules: ScheduleRuleSet, date: LocalDate, bonusMinutesToday: Int): Int? =
        (if (date.dayOfWeek.value >= 6) rules.funWeekend else rules.funSchoolDay)?.plus(bonusMinutesToday)

    /**
     * Section 4.3: the decision for [app] at local time [now]. [alwaysAllowed] is the platform's own list (its app, phone,
     * SMS, contacts, clock, system essentials): those are never blocked. The first rule that blocks wins.
     */
    fun decide(rules: ScheduleRuleSet, app: String, alwaysAllowed: Boolean, now: LocalDateTime, state: ScheduleState): ScheduleDecision {
        val allowance = funAllowance(rules, now.toLocalDate(), state.bonusMinutesToday)
        val used = state.funMinutesUsedToday
        val (mode, endsAt) = modeAt(rules.slots, now)
        fun out(reason: ScheduleDecision.Reason?) = ScheduleDecision(
            if (reason == null) ScheduleDecision.Decision.ALLOW else ScheduleDecision.Decision.BLOCK,
            reason, mode, allowance?.let { maxOf(0, it - used) }, endsAt,
        )
        if (alwaysAllowed) return out(null)
        val category = rules.appCategories[app] ?: AppCategory.FUN
        if (state.locked) return out(ScheduleDecision.Reason.LOCKED)
        val bedtimeCommand = state.bedtimeUntil?.let { it > now } == true
        if ((bedtimeCommand || mode == ScheduleMode.BEDTIME) && category != AppCategory.ALWAYS) return out(ScheduleDecision.Reason.BEDTIME)
        if (category == AppCategory.BLOCKED) return out(ScheduleDecision.Reason.BLOCKED)
        if (mode == ScheduleMode.QUIET && category != AppCategory.ALWAYS) return out(ScheduleDecision.Reason.QUIET)
        if (category == AppCategory.FUN) {
            if (mode == ScheduleMode.SCHOOL) return out(ScheduleDecision.Reason.SCHOOL)
            if (mode == ScheduleMode.HOMEWORK) return out(ScheduleDecision.Reason.HOMEWORK)
            if (mode == ScheduleMode.FREE && allowance != null && used >= allowance) return out(ScheduleDecision.Reason.FUN_TIME_USED)
        }
        return out(null)
    }

    /**
     * Section 4.4: `bedtime_until` for a BEDTIME command at [now]. The end of a bedtime slot in force now (the latest end if
     * several), else of the earliest one starting after now and at most 12 hours ahead, else the first 06:00 after now.
     */
    fun bedtimeUntil(slots: List<ScheduleSlot>, now: LocalDateTime): LocalDateTime {
        val runs = slots.filter { it.kind == ScheduleMode.BEDTIME }.flatMap { runs(it, now) }
        val inForce = runs.filter { it.start <= now && now < it.end }
        val pick = inForce.ifEmpty {
            val soon = runs.filter { it.start > now && it.start <= now.plusHours(12) }
            val first = soon.minOfOrNull { it.start }
            soon.filter { it.start == first }
        }
        pick.maxOfOrNull { it.end }?.let { return it }
        val six = now.toLocalDate().atTime(6, 0)
        return if (six > now) six else six.plusDays(1)
    }
}
