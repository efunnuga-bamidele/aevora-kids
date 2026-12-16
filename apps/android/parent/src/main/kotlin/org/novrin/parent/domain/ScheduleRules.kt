package org.novrin.parent.domain

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Ported from the website's lib/schedule-rules.ts and the app-list rules of lib/device-controls.ts (appRows, isShown,
 * isPackageName, isProtectedSystemPackage). Keep the two in step; the tests mirror tests/schedule-rules.test.ts.
 * Schedules, app categories and fun time per child live in three rule_set columns: modes {"slots": [...]},
 * app_categories {"<package>": category} and daily_caps. Reads are tolerant; a save changes one column only and keeps
 * every stored key it does not change.
 */
object ScheduleRules {
    val SLOT_KINDS = listOf("bedtime", "quiet", "school", "homework", "free")
    val CATEGORIES = listOf("always", "study", "fun", "blocked")
    const val MAX_CAP_MINUTES = 720
    const val MAX_SLOTS = 50
    const val MAX_CATEGORY_ENTRIES = 500
    const val NOVRIN_PACKAGE = "org.novrin.kids"

    data class Slot(val kind: String, val days: List<Int>, val from: String, val to: String) {
        /** Runs past midnight into the next day (to earlier than from). */
        val pastMidnight get() = to < from
    }

    /** Fun minutes per day; null is no limit (the cap is opt-in, SHARED_RULES 4.1). */
    data class Caps(val funSchoolDay: Int?, val funWeekend: Int?)

    val NO_CAPS = Caps(null, null)

    private val TIME_RE = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")
    private val PACKAGE_RE = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")

    fun isPackageName(s: String) = s.length <= 255 && PACKAGE_RE.matches(s)

    private fun usable(p: String) = isPackageName(p) && p != NOVRIN_PACKAGE

    private val SYSTEM_PREFIXES = listOf(
        "android.", "com.android.", "com.google.android.gms", "com.google.android.gsf", "com.google.android.networkstack",
        "com.google.android.permissioncontroller", "com.google.android.packageinstaller", "com.google.android.ext.",
        "com.google.android.apps.nexuslauncher",
    )

    /** Parts of Android that must never be turned off or banned (Chrome is a normal app despite its name). */
    fun isProtectedSystemPackage(pkg: String) =
        pkg == "android" || (pkg != "com.android.chrome" && SYSTEM_PREFIXES.any { pkg.startsWith(it) })

    private fun raw(e: JsonElement?): Map<String, JsonElement> = e as? JsonObject ?: emptyMap()

    private fun int(e: JsonElement?): Int? = (e as? JsonPrimitive)?.takeIf { !it.isString }?.let { p ->
        p.intOrNull ?: p.content.toDoubleOrNull()?.takeIf { it % 1.0 == 0.0 && it in -1e9..1e9 }?.toInt()
    }

    /** A stored slot as the phones read it, or null if it is invalid (unknown kind, bad time, from equal to to, no valid day). */
    fun parseSlot(v: JsonElement?): Slot? {
        val o = v as? JsonObject ?: return null
        val kind = (o["kind"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        if (kind !in SLOT_KINDS) return null
        val from = (o["from"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val to = (o["to"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        if (!TIME_RE.matches(from) || !TIME_RE.matches(to) || from == to) return null
        val days = (o["days"] as? JsonArray ?: return null).mapNotNull(::int).filter { it in 1..7 }.distinct().sorted()
        if (days.isEmpty()) return null
        return Slot(kind, days, from, to)
    }

    /** Tolerant read of rule_set.modes: the valid slots, at most 50. */
    fun parseSlots(modes: JsonElement?): List<Slot> =
        (raw(modes)["slots"] as? JsonArray)?.mapNotNull(::parseSlot)?.take(MAX_SLOTS) ?: emptyList()

    /** Tolerant read of rule_set.app_categories: valid packages with a known category other than fun (absent = fun). */
    fun parseCategories(json: JsonElement?): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for ((p, c) in raw(json)) {
            if (out.size >= MAX_CATEGORY_ENTRIES) break
            val cat = (c as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (usable(p) && cat in setOf("always", "study", "blocked")) out[p] = cat!!
        }
        return out
    }

    private fun minutes(e: JsonElement?) = int(e)?.takeIf { it in 0..MAX_CAP_MINUTES }

    /** Tolerant read of rule_set.daily_caps: a missing or invalid value is null (no limit). */
    fun parseCaps(json: JsonElement?): Caps = raw(json).let { Caps(minutes(it["fun_school_day"]), minutes(it["fun_weekend"])) }

    /** A checked value, or the errors by field name in the website's words. */
    sealed interface Checked<out T> {
        data class Ok<T>(val value: T) : Checked<T>
        data class Errors(val errors: Map<String, String>) : Checked<Nothing>
    }

    /** Fun time from the two boxes; an empty box is no limit (null). */
    fun checkCaps(schoolDay: String, weekend: String): Checked<Caps> {
        val errors = linkedMapOf<String, String>()
        fun field(name: String, v: String): Int? {
            val t = v.trim()
            if (t.isEmpty()) return null
            val n = t.takeIf { Regex("^\\d+$").matches(it) }?.toBigInteger()
            if (n == null || n > MAX_CAP_MINUTES.toBigInteger()) {
                errors[name] = "Enter whole minutes from 0 to $MAX_CAP_MINUTES."
                return null
            }
            return n.toInt()
        }
        val caps = Caps(field("fun_school_day", schoolDay), field("fun_weekend", weekend))
        return if (errors.isEmpty()) Checked.Ok(caps) else Checked.Errors(errors)
    }

    /** A time slot from the form: kind, days (1 = Monday to 7 = Sunday), from and to as HH:MM. */
    fun checkSlot(kind: String, days: List<String>, from: String, to: String): Checked<Slot> {
        val errors = linkedMapOf<String, String>()
        if (kind.trim() !in SLOT_KINDS) errors["kind"] = "Choose what kind of time this is."
        val ds = days.map { it.trim() }
        if (ds.isEmpty()) errors["days"] = "Tick at least one day."
        else if (ds.any { !Regex("^[1-7]$").matches(it) }) errors["days"] = "Choose days from Monday to Sunday."
        val f = from.trim()
        val t = to.trim()
        if (!TIME_RE.matches(f) || !TIME_RE.matches(t)) errors["time"] = "Enter both times as HH:MM, e.g. 21:00."
        else if (f == t) errors["time"] = "The start and end times must be different."
        if (errors.isNotEmpty()) return Checked.Errors(errors)
        return Checked.Ok(Slot(kind.trim(), ds.map { it.toInt() }.distinct().sorted(), f, t))
    }

    /** An app's category; [pkg] comes from the app list or, as a fallback, typed by the parent. */
    fun checkCategory(pkg: String, category: String): Checked<Pair<String, String>> {
        val p = pkg.trim()
        if (p == NOVRIN_PACKAGE) return Checked.Errors(mapOf("package" to "Novrin Kids always works. It can't be put in a category."))
        if (!isPackageName(p)) return Checked.Errors(mapOf("package" to "Enter the app's package name, e.g. com.zhiliaoapp.musically (letters, digits and dots)."))
        if (category !in CATEGORIES) return Checked.Errors(mapOf("category" to "Choose Always, Study, Fun or Blocked."))
        return Checked.Ok(p to category)
    }

    /** The stored columns a change reads. */
    data class Stored(val modes: JsonElement? = null, val appCategories: JsonElement? = null, val dailyCaps: JsonElement? = null)

    /** One change; each writes exactly one rule_set column. */
    sealed interface Change {
        data class SetCaps(val caps: Caps) : Change
        data class AddSlot(val slot: Slot) : Change
        data class RemoveSlot(val slot: Slot) : Change
        /** Puts [new] where [old] is, keeping the list's order; appends [new] (like AddSlot) when [old] is not found. */
        data class ReplaceSlot(val old: Slot, val new: Slot) : Change
        data class SetCategory(val pkg: String, val category: String) : Change
    }

    /** The one rule_set column ("modes", "app_categories" or "daily_caps") a change sets, with its new value; other keys in it are kept. */
    fun patch(stored: Stored?, change: Change): Checked<Pair<String, JsonObject>> = when (change) {
        is Change.SetCaps -> {
            // A cap set to no limit removes its key, so the phones see no cap for that kind of day.
            val caps = LinkedHashMap(raw(stored?.dailyCaps))
            for ((k, v) in listOf("fun_school_day" to change.caps.funSchoolDay, "fun_weekend" to change.caps.funWeekend)) {
                if (v == null) caps.remove(k) else caps[k] = JsonPrimitive(v)
            }
            Checked.Ok("daily_caps" to JsonObject(caps))
        }
        is Change.AddSlot, is Change.RemoveSlot, is Change.ReplaceSlot -> {
            val slots = parseSlots(stored?.modes)
            val full = Checked.Errors(mapOf("form" to "You can have up to $MAX_SLOTS time slots. Remove one first."))
            val next = when (change) {
                is Change.AddSlot -> {
                    if (slots.size >= MAX_SLOTS) return full
                    slots + change.slot
                }
                is Change.ReplaceSlot -> {
                    val i = slots.indexOf(change.old)
                    if (i >= 0) slots.take(i) + change.new + slots.drop(i + 1)
                    else if (slots.size >= MAX_SLOTS) return full
                    else slots + change.new
                }
                else -> {
                    val i = slots.indexOf((change as Change.RemoveSlot).slot)
                    if (i < 0) slots else slots.take(i) + slots.drop(i + 1)
                }
            }
            val modes = LinkedHashMap(raw(stored?.modes))
            modes["slots"] = JsonArray(next.map(::slotJson))
            Checked.Ok("modes" to JsonObject(modes))
        }
        is Change.SetCategory -> {
            val cats = LinkedHashMap(raw(stored?.appCategories))
            val had = cats.remove(change.pkg) != null
            if (change.category != "fun") {
                if (!had && cats.size >= MAX_CATEGORY_ENTRIES) {
                    return Checked.Errors(mapOf("form" to "You can set up to $MAX_CATEGORY_ENTRIES apps. Set some back to Fun first."))
                }
                cats[change.pkg] = JsonPrimitive(change.category)
            }
            Checked.Ok("app_categories" to JsonObject(cats))
        }
    }

    fun slotJson(s: Slot) = JsonObject(
        linkedMapOf("kind" to JsonPrimitive(s.kind), "days" to JsonArray(s.days.map(::JsonPrimitive)), "from" to JsonPrimitive(s.from), "to" to JsonPrimitive(s.to)),
    )

    /** One device_app row as reported by a phone. */
    data class Reported(val pkg: String, val label: String, val system: Boolean)

    /** One app in the picker: reported apps merged across a child's devices, plus set apps no device reports. */
    data class AppRow(val pkg: String, val label: String, val system: Boolean, val installed: Boolean, val category: String) {
        val name get() = label.ifEmpty { pkg }
    }

    /**
     * device_app rows merged by package (first non-empty label; system only if every device says so), Novrin Kids left
     * out, each with its category (absent = fun), plus any app with a category that no device reports. Sorted by name.
     */
    fun appRows(reported: List<Reported>, categories: Map<String, String>): List<AppRow> {
        val byPkg = linkedMapOf<String, AppRow>()
        for (r in reported) {
            if (r.pkg == NOVRIN_PACKAGE) continue
            val seen = byPkg[r.pkg]
            byPkg[r.pkg] = if (seen == null) AppRow(r.pkg, r.label.trim(), r.system, true, categories[r.pkg] ?: "fun")
            else seen.copy(label = seen.label.ifEmpty { r.label.trim() }, system = seen.system && r.system)
        }
        for ((p, c) in categories) if (p !in byPkg) byPkg[p] = AppRow(p, "", false, false, c)
        return byPkg.values.sortedBy { it.name.lowercase() }
    }

    /** Whether a row is shown: system apps only when asked for, unless the parent has given them a category. */
    fun isShown(a: AppRow, showSystem: Boolean) = showSystem || !a.system || a.category != "fun"

    /** The picker's rows for a search: shown rows whose name or package contains [query] (any case). */
    fun filter(rows: List<AppRow>, query: String, showSystem: Boolean): List<AppRow> {
        val q = query.trim().lowercase()
        return rows.filter { isShown(it, showSystem) && (q.isEmpty() || q in it.name.lowercase() || q in it.pkg.lowercase()) }
    }
}
