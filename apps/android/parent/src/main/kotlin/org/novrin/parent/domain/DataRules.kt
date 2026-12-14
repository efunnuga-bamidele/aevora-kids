package org.novrin.parent.domain

import org.novrin.parent.domain.ScheduleRules.Checked
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeParseException

/**
 * Ported from the website's lib/data-rules.ts and the list rules of app/(app)/data/page.tsx (strict mode rows, the
 * per-app picker). Keep the two in step; the tests mirror tests/data-rules.test.ts. Each data limit is one data_rule
 * row of a child; only the fields its kind uses are set, the rest are null.
 */
object DataRules {
    val KINDS = listOf("daily", "date", "weekday", "weekly", "monthly", "per_app", "window", "strict_allow")
    val NETWORKS = listOf("mobile", "wifi")
    val NETWORK_LABELS = mapOf("mobile" to "Mobile data", "wifi" to "Wi-Fi")
    const val MAX_MB = 100000
    const val BYTES_PER_MB = 1_000_000.0
    /** Index + 1 is the stored weekday (1 = Monday). */
    val WEEKDAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

    private val TIME_RE = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")
    private val APP_RE = Regex("^[A-Za-z0-9._-]{1,100}$")
    private val DATE_RE = Regex("^\\d{4}-\\d{2}-\\d{2}$")
    private val LAGOS: ZoneId = ZoneId.of("Africa/Lagos")

    data class TimeWindow(val from: String, val to: String)

    /** One data_rule row's value as stored (DataRuleValue on the website). */
    data class Rule(
        val kind: String,
        val network: String = "mobile",
        val app: String? = null,
        val onDate: String? = null,
        val weekday: Int? = null,
        val limitMb: Int? = null,
        val timeWindow: TimeWindow? = null,
    )

    /** A stored rule with its row id. */
    data class StoredRule(val id: String, val rule: Rule)

    /**
     * The form's fields as typed (each trimmed here): [limitMb] for every kind but window and strict_allow, [app] for
     * per_app and strict_allow, [onDate] (YYYY-MM-DD) for date, [weekday] ("1" to "7") for weekday, [from] and [to]
     * (HH:MM) for window. per_app may instead send [pick], an app chosen from the phone's list.
     */
    data class Form(
        val kind: String,
        val network: String = "",
        val limitMb: String = "",
        val app: String = "",
        val pick: String = "",
        val onDate: String = "",
        val weekday: String = "",
        val from: String = "",
        val to: String = "",
    )

    private fun isRealDate(s: String): Boolean = DATE_RE.matches(s) && try {
        LocalDate.parse(s).toString() == s
    } catch (_: DateTimeParseException) {
        false
    }

    /**
     * Checks one submitted rule. A picked app wins over a typed one, but only a package in [reported] (the apps the
     * child's phones sent) is accepted; strict_allow ignores the picker.
     */
    fun check(form: Form, reported: Set<String> = emptySet()): Checked<Rule> {
        val kind = form.kind.trim()
        if (kind !in KINDS) return Checked.Errors(mapOf("form" to "Unknown kind of limit."))
        val errors = linkedMapOf<String, String>()
        val network = form.network.trim().ifEmpty { "mobile" }
        if (network !in NETWORKS) errors["network"] = "Choose mobile data or Wi-Fi."
        var rule = Rule(kind, network)

        if (kind != "window" && kind != "strict_allow") {
            val mb = form.limitMb.trim()
            if (!Regex("^\\d+$").matches(mb) || BigInteger(mb) > BigInteger.valueOf(MAX_MB.toLong())) {
                errors["limit_mb"] = "Enter a whole number of MB from 0 to $MAX_MB."
            } else rule = rule.copy(limitMb = mb.toInt())
        }
        if (kind == "per_app" || kind == "strict_allow") {
            val pick = if (kind == "per_app") form.pick.trim() else ""
            val app = pick.ifEmpty { form.app.trim() }
            if (pick.isNotEmpty() && pick !in reported) errors["app"] = "That app is not on the phone's list. Choose it again, or type its name below."
            else if (!APP_RE.matches(app)) errors["app"] = "Enter the app name, e.g. com.whatsapp (letters, digits, dots, dashes; up to 100)."
            else rule = rule.copy(app = app)
        }
        if (kind == "date") {
            val d = form.onDate.trim()
            if (!isRealDate(d)) errors["on_date"] = "Choose a date." else rule = rule.copy(onDate = d)
        }
        if (kind == "weekday") {
            val w = form.weekday.trim()
            if (!Regex("^[1-7]$").matches(w)) errors["weekday"] = "Choose a day of the week." else rule = rule.copy(weekday = w.toInt())
        }
        if (kind == "window") {
            val from = form.from.trim()
            val to = form.to.trim()
            if (!TIME_RE.matches(from) || !TIME_RE.matches(to)) errors["window"] = "Enter both times as HH:MM."
            else if (from >= to) errors["window"] = "The start time must be before the end time."
            else rule = rule.copy(timeWindow = TimeWindow(from, to))
        }
        return if (errors.isEmpty()) Checked.Ok(rule) else Checked.Errors(errors)
    }

    /** Rules that may exist at most once per child: two rules with the same key are the same limit. */
    private fun sameKey(a: Rule, b: Rule): Boolean {
        if (a.kind != b.kind || a.network != b.network) return false
        return when (a.kind) {
            "daily", "weekly", "monthly" -> true
            "date" -> a.onDate == b.onDate
            "weekday" -> a.weekday == b.weekday
            "per_app", "strict_allow" -> a.app == b.app
            "window" -> a.timeWindow == b.timeWindow
            else -> false
        }
    }

    /** Update [updateId] in place (or insert when null), then delete [deleteIds]. */
    data class SavePlan(val updateId: String?, val deleteIds: List<String>)

    /**
     * How to save [value] against the child's [existing] rules: a rule with the same key (one daily/weekly/monthly per
     * network, one per date, weekday or app, no identical windows) is updated in place and any further duplicates are
     * deleted. Otherwise the rule is inserted.
     */
    fun planSave(existing: List<StoredRule>, value: Rule): SavePlan {
        val matches = existing.filter { sameKey(it.rule, value) }.map { it.id }
        return SavePlan(matches.firstOrNull(), matches.drop(1))
    }

    /** Today's date (YYYY-MM-DD) in Africa/Lagos, the day data_usage rows are keyed by. */
    fun lagosDate(nowMs: Long): String = Instant.ofEpochMilli(nowMs).atZone(LAGOS).toLocalDate().toString()

    /** The first day of [date]'s month (YYYY-MM-01), for this month's usage. */
    fun monthStart(date: String): String = date.substring(0, 8) + "01"

    data class DayLimit(val limitMb: Int, val source: String)

    /** The limit that applies on [date], same precedence as the devices use: date, then weekday, then daily. */
    fun dayLimit(rules: List<Rule>, date: String): DayLimit? {
        rules.firstOrNull { it.kind == "date" && it.onDate == date }?.limitMb?.let { return DayLimit(it, "date") }
        val weekday = LocalDate.parse(date).dayOfWeek.value
        rules.firstOrNull { it.kind == "weekday" && it.weekday == weekday }?.limitMb?.let { return DayLimit(it, "weekday") }
        rules.firstOrNull { it.kind == "daily" }?.limitMb?.let { return DayLimit(it, "daily") }
        return null
    }

    /** One data_usage row: bytes one device used for one app on one day. */
    data class Usage(val app: String, val bytes: Long, val deviceId: String = "")

    data class AppUsage(val app: String, val mb: Double)

    /** Sums usage rows (across devices) per app, in MB (1 MB = 1,000,000 bytes), biggest first. */
    fun usageByApp(rows: List<Usage>): List<AppUsage> {
        val by = linkedMapOf<String, Long>()
        for (r in rows) by[r.app] = (by[r.app] ?: 0L) + r.bytes
        return by.map { (app, bytes) -> AppUsage(app, bytes / BYTES_PER_MB) }
            .sortedWith(compareByDescending<AppUsage> { it.mb }.thenBy { it.app })
    }

    /** "12.3 MB", rounded to one decimal place ("2 MB" for a whole number, as the website shows it). */
    fun formatMb(mb: Double): String {
        val tenths = Math.round(mb * 10)
        return if (tenths % 10 == 0L) "${tenths / 10} MB" else "${tenths / 10.0} MB"
    }

    /** Package to the app's name as the child's phones report it (first non-empty label), Novrin Kids included. */
    fun appLabels(reported: List<ScheduleRules.Reported>): Map<String, String> {
        val labels = linkedMapOf<String, String>()
        for (r in reported) if (r.label.isNotBlank() && r.pkg !in labels) labels[r.pkg] = r.label.trim()
        return labels
    }

    /** The app's name when a phone reported one, otherwise its package. */
    fun appName(labels: Map<String, String>, pkg: String): String =
        labels[pkg].orEmpty()
            .ifEmpty { pkg } // no phone reported a name: show the package

    /** One row of the Strict mode list: an app, and the id of its strict_allow rule when it is allowed. */
    data class AllowRow(val pkg: String, val label: String, val system: Boolean, val installed: Boolean, val ruleId: String?) {
        val name get() = label.ifEmpty { pkg }

        /** The small line under the name, as the website shows it. */
        val detail get() = pkg + (if (installed) "" else " (not installed)") + (if (ruleId != null) " · allowed on mobile data" else "")
    }

    /**
     * The child's reported apps (merged across phones as DeviceControls.appRows, Novrin Kids left out) marked with
     * their strict_allow rule, plus allowed apps no phone reports (installed false). Sorted by name.
     */
    fun allowRows(reported: List<ScheduleRules.Reported>, allowed: List<StoredRule>): List<AllowRow> {
        val ids = linkedMapOf<String, String>()
        for (r in allowed) r.rule.app?.let { if (it !in ids) ids[it] = r.id }
        val rows = DeviceControls.appRows(reported, DeviceControls.Controls())
            .map { AllowRow(it.pkg, it.label, it.system, it.installed, ids[it.pkg]) }.toMutableList()
        for ((pkg, id) in ids) if (rows.none { it.pkg == pkg }) rows += AllowRow(pkg, "", false, false, id)
        return rows.sortedBy { it.name.lowercase() }
    }

    /** The Strict mode rows shown: system apps only when asked for, but always an allowed one. */
    fun strictShown(rows: List<AllowRow>, showSystem: Boolean) = rows.filter { showSystem || !it.system || it.ruleId != null }

    /** The apps a per-app limit can be picked from: the child's reported apps, system apps only when asked for. */
    fun pickable(reported: List<ScheduleRules.Reported>, showSystem: Boolean) =
        DeviceControls.appRows(reported, DeviceControls.Controls()).filter { showSystem || !it.system }
}
