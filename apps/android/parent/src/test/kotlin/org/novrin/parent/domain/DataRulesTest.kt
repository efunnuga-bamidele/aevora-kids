package org.novrin.parent.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.parent.domain.DataRules.AppUsage
import org.novrin.parent.domain.DataRules.DayLimit
import org.novrin.parent.domain.DataRules.Form
import org.novrin.parent.domain.DataRules.Rule
import org.novrin.parent.domain.DataRules.SavePlan
import org.novrin.parent.domain.DataRules.StoredRule
import org.novrin.parent.domain.DataRules.TimeWindow
import org.novrin.parent.domain.DataRules.Usage
import org.novrin.parent.domain.ScheduleRules.Checked
import org.novrin.parent.domain.ScheduleRules.Reported
import java.time.Instant

/** The website's tests/data-rules.test.ts, ported, plus the Strict mode rows the page shows. */
class DataRulesTest {
    private fun check(f: Form, reported: Set<String> = emptySet()) = DataRules.check(f, reported)
    private fun ok(f: Form, reported: Set<String> = emptySet()) = (check(f, reported) as? Checked.Ok)?.value
    private fun errors(f: Form, reported: Set<String> = emptySet()) = (check(f, reported) as? Checked.Errors)?.errors ?: emptyMap()
    private fun stored(id: String, r: Rule) = StoredRule(id, r)
    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test fun `accepts a daily limit and stores only its fields (network defaults to mobile)`() {
        assertEquals(Rule("daily", limitMb = 200), ok(Form("daily", limitMb = "200", app = "ignored", onDate = "2026-12-25")))
    }

    @Test fun `accepts MB from 0 to 100000 and rejects anything else`() {
        assertEquals(Rule("weekly", limitMb = 0), ok(Form("weekly", limitMb = "0")))
        assertEquals(Rule("monthly", limitMb = 100000), ok(Form("monthly", limitMb = "100000")))
        for (mb in listOf("100001", "-1", "1.5", "", "ten", "99999999999999999999")) {
            assertEquals("Enter a whole number of MB from 0 to 100000.", errors(Form("daily", limitMb = mb))["limit_mb"], mb)
        }
    }

    @Test fun `checks the date, weekday and app of keyed limits`() {
        assertEquals(Rule("date", "wifi", onDate = "2026-12-25", limitMb = 500), ok(Form("date", network = "wifi", onDate = "2026-12-25", limitMb = "500")))
        assertEquals("Choose a date.", errors(Form("date", onDate = "2026-02-30", limitMb = "5"))["on_date"])
        assertEquals(Rule("weekday", weekday = 7, limitMb = 5), ok(Form("weekday", weekday = "7", limitMb = "5")))
        assertEquals("Choose a day of the week.", errors(Form("weekday", weekday = "8", limitMb = "5"))["weekday"])
        assertTrue("weekday" in errors(Form("weekday", weekday = "0", limitMb = "5")))
        assertEquals(Rule("per_app", app = "com.whatsapp", limitMb = 30), ok(Form("per_app", app = "com.whatsapp", limitMb = "30")))
        assertTrue("app" in errors(Form("per_app", app = "", limitMb = "30")))
    }

    @Test fun `strict mode entries need an app and no MB`() {
        assertEquals(Rule("strict_allow", app = "org.khanacademy"), ok(Form("strict_allow", app = "org.khanacademy")))
        assertEquals(
            "Enter the app name, e.g. com.whatsapp (letters, digits, dots, dashes; up to 100).",
            errors(Form("strict_allow", app = "two words"))["app"],
        )
    }

    @Test fun `time windows need HH-MM with from before to`() {
        assertEquals(Rule("window", timeWindow = TimeWindow("16:00", "19:30")), ok(Form("window", from = "16:00", to = "19:30")))
        assertEquals("The start time must be before the end time.", errors(Form("window", from = "19:00", to = "16:00"))["window"])
        for ((from, to) in listOf("16:00" to "16:00", "4:00" to "19:00", "24:00" to "23:00", "16:60" to "18:00", "" to "18:00")) {
            assertNotNull(errors(Form("window", from = from, to = to))["window"], "$from-$to")
        }
    }

    @Test fun `rejects an unknown kind or network`() {
        assertEquals(mapOf("form" to "Unknown kind of limit."), errors(Form("hourly", limitMb = "5")))
        assertEquals("Choose mobile data or Wi-Fi.", errors(Form("daily", limitMb = "5", network = "satellite"))["network"])
    }

    private val existing = listOf(
        stored("d1", Rule("daily", limitMb = 100)),
        stored("d2", Rule("daily", "wifi", limitMb = 900)),
        stored("t1", Rule("date", onDate = "2026-12-25", limitMb = 500)),
        stored("w1", Rule("weekday", weekday = 6, limitMb = 300)),
        stored("a1", Rule("per_app", app = "com.whatsapp", limitMb = 30)),
        stored("s1", Rule("strict_allow", app = "com.whatsapp")),
        stored("x1", Rule("window", timeWindow = TimeWindow("16:00", "19:00"))),
    )
    private fun updateId(r: Rule) = DataRules.planSave(existing, r).updateId

    @Test fun `replaces the one daily, weekly or monthly row per network`() {
        assertEquals(SavePlan("d1", emptyList()), DataRules.planSave(existing, Rule("daily", limitMb = 150)))
        assertEquals(SavePlan("d2", emptyList()), DataRules.planSave(existing, Rule("daily", "wifi", limitMb = 1)))
        assertEquals(SavePlan(null, emptyList()), DataRules.planSave(existing, Rule("weekly", limitMb = 1)))
    }

    @Test fun `keeps dates, weekdays and apps unique`() {
        assertEquals("t1", updateId(Rule("date", onDate = "2026-12-25", limitMb = 1)))
        assertNull(updateId(Rule("date", onDate = "2026-12-26", limitMb = 1)))
        assertEquals("w1", updateId(Rule("weekday", weekday = 6, limitMb = 1)))
        assertNull(updateId(Rule("weekday", weekday = 7, limitMb = 1)))
        assertEquals("a1", updateId(Rule("per_app", app = "com.whatsapp", limitMb = 1)))
        assertEquals("s1", updateId(Rule("strict_allow", app = "com.whatsapp")))
        assertNull(updateId(Rule("strict_allow", app = "org.khanacademy")))
    }

    @Test fun `allows several windows but not an identical one`() {
        assertEquals("x1", updateId(Rule("window", timeWindow = TimeWindow("16:00", "19:00"))))
        assertNull(updateId(Rule("window", timeWindow = TimeWindow("06:00", "07:00"))))
    }

    @Test fun `deletes extra duplicates already stored`() {
        val dup = listOf(stored("a", Rule("monthly", limitMb = 1)), stored("b", Rule("monthly", limitMb = 2)), stored("c", Rule("monthly", limitMb = 3)))
        assertEquals(SavePlan("a", listOf("b", "c")), DataRules.planSave(dup, Rule("monthly", limitMb = 4)))
    }

    @Test fun `sums bytes per app across devices in MB of 1,000,000 bytes, biggest first`() {
        assertEquals(
            listOf(AppUsage("org.khan", 9.0), AppUsage("com.whatsapp", 2.0)),
            DataRules.usageByApp(listOf(Usage("com.whatsapp", 1_500_000, "d1"), Usage("org.khan", 9_000_000, "d1"), Usage("com.whatsapp", 500_000, "d2"))),
        )
        assertEquals("12.3 MB", DataRules.formatMb(12.345))
        assertEquals("2 MB", DataRules.formatMb(2.0))
    }

    @Test fun `uses the Lagos calendar day`() {
        assertEquals("2026-12-14", DataRules.lagosDate(ms("2026-12-13T23:30:00Z"))) // 00:30 in Lagos
        assertEquals("2026-12-13", DataRules.lagosDate(ms("2026-12-13T22:59:00Z")))
        assertEquals("2026-12-01", DataRules.monthStart("2026-12-14"))
    }

    @Test fun `picks the date override, then the weekday, then the daily limit`() {
        val rules = listOf(Rule("daily", limitMb = 100), Rule("weekday", weekday = 6, limitMb = 300), Rule("date", onDate = "2026-12-25", limitMb = 500))
        assertEquals(DayLimit(500, "date"), DataRules.dayLimit(rules, "2026-12-25"))
        assertEquals(DayLimit(300, "weekday"), DataRules.dayLimit(rules, "2026-12-12")) // a Saturday
        assertEquals(DayLimit(100, "daily"), DataRules.dayLimit(rules, "2026-12-14"))
        assertNull(DataRules.dayLimit(emptyList(), "2026-12-14"))
    }

    private val reported = listOf(
        Reported("com.whatsapp", "", false),
        Reported("com.whatsapp", " WhatsApp ", false),
        Reported("com.google.android.youtube", "YouTube", true),
        Reported("org.novrin.kids", "Novrin Kids", false),
    )

    @Test fun `shows an app by the name its phone reported, or by its package when none did`() {
        val labels = DataRules.appLabels(reported)
        assertEquals("WhatsApp", DataRules.appName(labels, "com.whatsapp"))
        assertEquals("YouTube", DataRules.appName(labels, "com.google.android.youtube"))
        assertEquals("Novrin Kids", DataRules.appName(labels, "org.novrin.kids"))
        assertEquals("org.khanacademy", DataRules.appName(labels, "org.khanacademy"))
        assertEquals("com.whatsapp", DataRules.appName(DataRules.appLabels(emptyList()), "com.whatsapp"))
    }

    @Test fun `marks allowed apps, keeps allowed apps no phone reports as not installed, and sorts by name`() {
        val rows = DataRules.allowRows(reported, listOf(stored("s1", Rule("strict_allow", app = "com.whatsapp")), stored("s2", Rule("strict_allow", app = "org.khanacademy"))))
        assertEquals(
            listOf(
                listOf("org.khanacademy", "", false, false, "s2"),
                listOf("com.whatsapp", "WhatsApp", true, false, "s1"),
                listOf("com.google.android.youtube", "YouTube", true, true, null),
            ),
            rows.map { listOf(it.pkg, it.label, it.installed, it.system, it.ruleId) },
        )
        assertEquals(
            listOf("org.khanacademy (not installed) · allowed on mobile data", "com.whatsapp · allowed on mobile data", "com.google.android.youtube"),
            rows.map { it.detail },
        )
        // System apps show only when asked for, unless allowed; the per-app picker leaves them out the same way.
        assertEquals(listOf("org.khanacademy", "com.whatsapp"), DataRules.strictShown(rows, showSystem = false).map { it.pkg })
        assertEquals(3, DataRules.strictShown(rows, showSystem = true).size)
        assertEquals(listOf("com.whatsapp"), DataRules.pickable(reported, showSystem = false).map { it.pkg })
        assertEquals(listOf("com.whatsapp", "com.google.android.youtube"), DataRules.pickable(reported, showSystem = true).map { it.pkg })
    }

    @Test fun `a per-app limit takes an app picked from the phone's list, or a valid typed name`() {
        val phones = setOf("com.google.android.youtube")
        val youtube = Rule("per_app", app = "com.google.android.youtube", limitMb = 50)
        assertEquals(youtube, ok(Form("per_app", pick = "com.google.android.youtube", limitMb = "50"), phones))
        assertEquals(youtube, ok(Form("per_app", pick = "com.google.android.youtube", app = "com.whatsapp", limitMb = "50"), phones))
        assertEquals(Rule("per_app", app = "com.whatsapp", limitMb = 50), ok(Form("per_app", pick = "", app = "com.whatsapp", limitMb = "50"), phones))
        assertEquals(
            "That app is not on the phone's list. Choose it again, or type its name below.",
            errors(Form("per_app", pick = "com.whatsapp", limitMb = "50"), phones)["app"],
        )
        for (f in listOf(Form("per_app", pick = "com.whatsapp", app = "com.whatsapp"), Form("per_app", app = "two words"), Form("per_app"))) {
            assertNotNull(errors(f.copy(limitMb = "50"), phones)["app"], f.toString())
        }
        // Strict mode uses its own app field, not the picker.
        assertNotNull(errors(Form("strict_allow", pick = "com.google.android.youtube"), phones)["app"])
    }
}
