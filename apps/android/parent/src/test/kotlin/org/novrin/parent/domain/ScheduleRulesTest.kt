package org.novrin.parent.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.parent.domain.ScheduleRules.AppRow
import org.novrin.parent.domain.ScheduleRules.Caps
import org.novrin.parent.domain.ScheduleRules.Change
import org.novrin.parent.domain.ScheduleRules.Checked
import org.novrin.parent.domain.ScheduleRules.NO_CAPS
import org.novrin.parent.domain.ScheduleRules.Reported
import org.novrin.parent.domain.ScheduleRules.Slot
import org.novrin.parent.domain.ScheduleRules.Stored

/** The website's tests/schedule-rules.test.ts, ported, plus the app picker's search. */
class ScheduleRulesTest {
    private fun j(s: String): JsonElement = Json.parseToJsonElement(s)
    private val bedtime = Slot("bedtime", listOf(7), "21:00", "06:00")
    private val school = Slot("school", listOf(1, 2, 3, 4, 5), "08:00", "14:00")
    private val bedtimeJson = """{"kind":"bedtime","days":[7],"from":"21:00","to":"06:00"}"""
    private val schoolJson = """{"kind":"school","days":[1,2,3,4,5],"from":"08:00","to":"14:00"}"""
    private fun pkgs(n: Int) = (0 until n).map { "com.example.app$it" }
    private fun patch(stored: Stored?, c: Change): Pair<String, JsonObject> =
        (ScheduleRules.patch(stored, c) as? Checked.Ok)?.value ?: error("refused: ${ScheduleRules.patch(stored, c)}")
    private fun <T> errors(c: Checked<T>) = (c as? Checked.Errors)?.errors ?: emptyMap()

    @Test fun `keeps valid slots, normalising days`() {
        assertEquals(Slot("school", listOf(1, 3, 5), "08:00", "14:00"), ScheduleRules.parseSlot(j("""{"kind":"school","days":[5,1,1,3],"from":"08:00","to":"14:00"}""")))
        assertEquals(listOf(bedtime, school), ScheduleRules.parseSlots(j("""{"slots":[$bedtimeJson,$schoolJson]}""")))
    }

    @Test fun `ignores invalid slots - unknown kind, bad time, no days, from equal to to`() {
        val bad = listOf(
            """{"kind":"party","days":[7],"from":"21:00","to":"06:00"}""", """{"kind":"bedtime","days":[7],"from":"24:00","to":"06:00"}""",
            """{"kind":"bedtime","days":[7],"from":"21:00","to":"6:00"}""", """{"kind":"bedtime","days":[],"from":"21:00","to":"06:00"}""",
            """{"kind":"bedtime","days":[7],"from":"21:00","to":"21:00"}""", """{"kind":"bedtime","days":[0,8,"1"],"from":"21:00","to":"06:00"}""",
            """{"kind":"bedtime","days":"1","from":"21:00","to":"06:00"}""", "null", "\"x\"",
        )
        assertEquals(listOf(school), ScheduleRules.parseSlots(j("""{"slots":[${bad.joinToString(",")},$schoolJson]}""")))
        for (m in listOf("null", "{}", """{"slots":"x"}""", "[]", "3")) assertEquals(emptyList<Slot>(), ScheduleRules.parseSlots(j(m)))
        assertEquals(emptyList<Slot>(), ScheduleRules.parseSlots(null))
    }

    @Test fun `reads at most 50 slots and knows when a slot runs past midnight`() {
        assertEquals(ScheduleRules.MAX_SLOTS, ScheduleRules.parseSlots(j("""{"slots":[${List(60) { schoolJson }.joinToString(",")}]}""")).size)
        assertTrue(bedtime.pastMidnight)
        assertFalse(school.pastMidnight)
    }

    @Test fun `keeps non-fun categories for usable packages only`() {
        assertEquals(
            mapOf("com.whatsapp" to "always", "org.khanacademy.android" to "study", "com.zhiliaoapp.musically" to "blocked"),
            ScheduleRules.parseCategories(j("""{"com.whatsapp":"always","org.khanacademy.android":"study","com.zhiliaoapp.musically":"blocked",
                "com.fun":"fun","com.odd":"maybe","bad name":"blocked","org.novrin.kids":"blocked"}""")),
        )
        assertEquals(emptyMap<String, String>(), ScheduleRules.parseCategories(j("null")))
        val many = pkgs(600).joinToString(",") { "\"$it\":\"blocked\"" }
        assertEquals(ScheduleRules.MAX_CATEGORY_ENTRIES, ScheduleRules.parseCategories(j("{$many}")).size)
    }

    @Test fun `reads a missing or invalid cap as no limit`() {
        assertEquals(NO_CAPS, ScheduleRules.parseCaps(j("null")))
        assertEquals(NO_CAPS, ScheduleRules.parseCaps(j("{}")))
        assertEquals(Caps(30, 0), ScheduleRules.parseCaps(j("""{"fun_school_day":30,"fun_weekend":0}""")))
        assertEquals(Caps(30, null), ScheduleRules.parseCaps(j("""{"fun_school_day":30}""")))
        assertEquals(NO_CAPS, ScheduleRules.parseCaps(j("""{"fun_school_day":721,"fun_weekend":1.5}""")))
        assertEquals(NO_CAPS, ScheduleRules.parseCaps(j("""{"fun_school_day":"30","fun_weekend":-1}""")))
    }

    @Test fun `reads fun time minutes 0 to 720`() {
        assertEquals(Checked.Ok(Caps(45, 720)), ScheduleRules.checkCaps("45", "720"))
        for (bad in listOf("721", "-1", "1.5", "abc", "99999999999999999999")) {
            assertTrue(errors(ScheduleRules.checkCaps(bad, "60"))["fun_school_day"]!!.contains("0 to 720"), bad)
        }
    }

    @Test fun `reads an empty fun time field as no limit`() {
        assertEquals(Checked.Ok(NO_CAPS), ScheduleRules.checkCaps("", " "))
        assertEquals(Checked.Ok(Caps(0, null)), ScheduleRules.checkCaps("0", ""))
    }

    @Test fun `reads a slot and rejects bad times, no days, bad days and unknown kinds`() {
        assertEquals(Checked.Ok(bedtime), ScheduleRules.checkSlot("bedtime", listOf("7"), "21:00", "06:00"))
        fun errs(kind: String = "school", days: List<String> = listOf("1"), from: String = "08:00", to: String = "14:00") =
            errors(ScheduleRules.checkSlot(kind, days, from, to))
        assertTrue(errs(from = "8:00").containsKey("time"))
        assertTrue(errs(to = "24:00").containsKey("time"))
        assertTrue(errs(to = "08:00")["time"]!!.contains("different"))
        assertTrue(errs(days = emptyList())["days"]!!.contains("at least one day"))
        assertTrue(errs(days = listOf("0")).containsKey("days"))
        assertTrue(errs(kind = "party").containsKey("kind"))
    }

    @Test fun `reads a category and refuses bad package names and Novrin Kids`() {
        assertEquals(Checked.Ok("com.whatsapp" to "always"), ScheduleRules.checkCategory("com.whatsapp", "always"))
        assertTrue(errors(ScheduleRules.checkCategory("org.novrin.kids", "blocked"))["package"]!!.contains("Novrin Kids"))
        assertTrue(errors(ScheduleRules.checkCategory("tik tok", "blocked")).containsKey("package"))
        assertTrue(errors(ScheduleRules.checkCategory("com.whatsapp", "sometimes")).containsKey("category"))
    }

    private val stored = Stored(
        modes = j("""{"slots":[$schoolJson],"future":1}"""),
        appCategories = j("""{"com.whatsapp":"always","program.exe":"blocked"}"""),
        dailyCaps = j("""{"fun_school_day":30,"fun_weekend":90,"other":true}"""),
    )

    @Test fun `sets exactly one column, keeping its other stored keys`() {
        assertEquals("daily_caps" to j("""{"fun_school_day":45,"fun_weekend":120,"other":true}"""), patch(stored, Change.SetCaps(Caps(45, 120))))
        assertEquals("modes" to j("""{"slots":[$schoolJson,$bedtimeJson],"future":1}"""), patch(stored, Change.AddSlot(bedtime)))
        assertEquals(
            "app_categories" to j("""{"com.whatsapp":"always","program.exe":"blocked","com.zhiliaoapp.musically":"blocked"}"""),
            patch(stored, Change.SetCategory("com.zhiliaoapp.musically", "blocked")),
        )
    }

    @Test fun `starts from nothing when the child has no rules yet`() {
        assertEquals("modes" to j("""{"slots":[$bedtimeJson]}"""), patch(null, Change.AddSlot(bedtime)))
        assertEquals("daily_caps" to j("""{"fun_school_day":60,"fun_weekend":120}"""), patch(null, Change.SetCaps(Caps(60, 120))))
        assertEquals("daily_caps" to j("{}"), patch(null, Change.SetCaps(NO_CAPS)))
    }

    @Test fun `an empty fun field removes only that daily_caps key`() {
        assertEquals("daily_caps" to j("""{"fun_weekend":45,"other":true}"""), patch(stored, Change.SetCaps(Caps(null, 45))))
        assertEquals("daily_caps" to j("""{"fun_school_day":30,"other":true}"""), patch(stored, Change.SetCaps(Caps(30, null))))
        assertEquals("daily_caps" to j("""{"other":true}"""), patch(stored, Change.SetCaps(NO_CAPS)))
    }

    @Test fun `removes the matching slot only`() {
        assertEquals("modes" to j("""{"slots":[$schoolJson,$bedtimeJson]}"""),
            patch(Stored(modes = j("""{"slots":[$bedtimeJson,$schoolJson,$bedtimeJson]}""")), Change.RemoveSlot(bedtime)))
        assertEquals("modes" to j("""{"slots":[$schoolJson]}"""), patch(Stored(modes = j("""{"slots":[$schoolJson]}""")), Change.RemoveSlot(bedtime)))
    }

    @Test fun `editing a slot keeps it in its place, or appends it when the old one is gone`() {
        val free = Slot("free", listOf(6, 7), "10:00", "12:00")
        val freeJson = """{"kind":"free","days":[6,7],"from":"10:00","to":"12:00"}"""
        val three = Stored(modes = j("""{"slots":[$bedtimeJson,$schoolJson,$freeJson],"x":1}"""))
        val edited = Slot("bedtime", listOf(6), "22:00", "07:00")
        val editedJson = """{"kind":"bedtime","days":[6],"from":"22:00","to":"07:00"}"""
        assertEquals("modes" to j("""{"slots":[$editedJson,$schoolJson,$freeJson],"x":1}"""), patch(three, Change.ReplaceSlot(bedtime, edited)))
        assertEquals("modes" to j("""{"slots":[$schoolJson,$editedJson]}"""),
            patch(Stored(modes = j("""{"slots":[$schoolJson]}""")), Change.ReplaceSlot(bedtime, edited)))
        val fullSlots = Stored(modes = j("""{"slots":[${List(ScheduleRules.MAX_SLOTS) { schoolJson }.joinToString(",")}]}"""))
        assertTrue(ScheduleRules.patch(fullSlots, Change.ReplaceSlot(school, edited)) is Checked.Ok, "editing a slot when full is allowed")
        assertTrue(ScheduleRules.patch(fullSlots, Change.ReplaceSlot(bedtime, edited)) is Checked.Errors, "a missing old slot is an add, refused when full")
    }

    @Test fun `stores Fun as no entry`() {
        assertEquals("app_categories" to j("""{"program.exe":"blocked"}"""), patch(stored, Change.SetCategory("com.whatsapp", "fun")))
    }

    @Test fun `refuses a 51st slot and a 501st category, but allows changing an existing one`() {
        val fullSlots = Stored(modes = j("""{"slots":[${List(ScheduleRules.MAX_SLOTS) { schoolJson }.joinToString(",")}]}"""))
        assertTrue(ScheduleRules.patch(fullSlots, Change.AddSlot(bedtime)) is Checked.Errors)
        val full = Stored(appCategories = j("{" + pkgs(ScheduleRules.MAX_CATEGORY_ENTRIES).joinToString(",") { "\"$it\":\"blocked\"" } + "}"))
        assertTrue(ScheduleRules.patch(full, Change.SetCategory("com.new.app", "blocked")) is Checked.Errors)
        assertTrue(ScheduleRules.patch(full, Change.SetCategory("com.example.app0", "study")) is Checked.Ok)
        assertTrue(ScheduleRules.patch(full, Change.SetCategory("com.new.app", "fun")) is Checked.Ok)
    }

    private val rows = ScheduleRules.appRows(
        listOf(
            Reported("com.whatsapp", "WhatsApp", false), Reported("com.whatsapp", "", false), Reported("org.novrin.kids", "Novrin Kids", false),
            Reported("com.android.settings", "Settings", true), Reported("com.android.calculator2", "Calculator", true),
        ),
        mapOf("com.android.calculator2" to "study", "com.zhiliaoapp.musically" to "blocked"),
    )

    @Test fun `merges reported apps, adds set apps not installed, and hides unset system apps`() {
        assertEquals(
            listOf(Triple("com.android.calculator2", "study", true), Triple("com.zhiliaoapp.musically", "blocked", false),
                Triple("com.android.settings", "fun", true), Triple("com.whatsapp", "fun", true)),
            rows.map { Triple(it.pkg, it.category, it.installed) },
        )
        assertEquals(listOf("com.android.calculator2", "com.zhiliaoapp.musically", "com.whatsapp"), rows.filter { ScheduleRules.isShown(it, false) }.map(AppRow::pkg))
        assertEquals(4, rows.filter { ScheduleRules.isShown(it, true) }.size)
    }

    @Test fun `the picker searches label and package, hiding system apps unless asked`() {
        assertEquals(listOf("com.whatsapp"), ScheduleRules.filter(rows, " whats ", false).map(AppRow::pkg))
        assertEquals(listOf("com.zhiliaoapp.musically"), ScheduleRules.filter(rows, "MUSICALLY", false).map(AppRow::pkg))
        assertEquals(emptyList<String>(), ScheduleRules.filter(rows, "settings", false).map(AppRow::pkg))
        assertEquals(listOf("com.android.settings"), ScheduleRules.filter(rows, "settings", true).map(AppRow::pkg))
        assertFalse(rows.single { it.pkg == "com.zhiliaoapp.musically" }.installed)
    }

    @Test fun `protected system packages are Android itself, not Chrome`() {
        assertTrue(ScheduleRules.isProtectedSystemPackage("android"))
        assertTrue(ScheduleRules.isProtectedSystemPackage("com.android.phone"))
        assertTrue(ScheduleRules.isProtectedSystemPackage("com.google.android.gms"))
        assertFalse(ScheduleRules.isProtectedSystemPackage("com.android.chrome"))
        assertFalse(ScheduleRules.isProtectedSystemPackage("com.whatsapp"))
    }
}
