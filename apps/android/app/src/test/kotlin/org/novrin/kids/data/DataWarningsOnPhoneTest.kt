package org.novrin.kids.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.novrin.kids.rules.DataWarning
import org.novrin.kids.store.Settings
import org.novrin.kids.testing.MemoryStore
import java.time.Instant
import java.time.LocalDate

/** The 80% warning and "used up" notices through the phone's path: cached rules, bytes, DATA +N, kept in [Settings]. */
class DataWarningsOnPhoneTest {
    private val settings = Settings(MemoryStore()).apply { cacheRules("data_rule", """[{"kind":"daily","limit_mb":50}]""") }
    private val decisions = DataDecisions(settings)
    /** Wednesday 2027-03-10, 13:00 in Lagos. */
    private val now = Instant.parse("2027-03-10T12:00:00Z").toEpochMilli()
    private val day = 24 * 3_600_000L
    private val mb = 1_000_000L

    private fun warnings(todayMb: Long, at: Long = now) =
        decisions.warnings(mapOf("com.game" to todayMb * mb, DataDecisions.OWN_PACKAGE to 30 * mb), todayMb * mb, todayMb * mb, at)

    @Test
    fun `the 80 percent warning is kept in settings, so it is given once per day`() {
        assertEquals(emptyList<DataWarning>(), warnings(39))
        assertEquals(listOf(DataWarning(DataWarning.Kind.WARN_80, 40.0, 50.0)), warnings(40))
        assertEquals(setOf("warn_80|2027-03-10"), settings.dataWarningsGiven)
        assertEquals(emptyList<DataWarning>(), DataDecisions(settings).warnings(mapOf("com.game" to 45 * mb), 0, 0, now))
        assertEquals(listOf(DataWarning.Kind.WARN_80), warnings(41, now + day).map { it.kind })
    }

    @Test
    fun `a DATA +N bonus counts in today's limit`() {
        settings.addDataBonus(LocalDate.parse("2027-03-10"), 50)
        assertEquals(emptyList<DataWarning>(), warnings(50))
        assertEquals(listOf(DataWarning(DataWarning.Kind.WARN_80, 80.0, 100.0)), warnings(80))
        assertEquals(listOf(DataWarning(DataWarning.Kind.DAILY_LIMIT, 100.0, 100.0)), warnings(100))
    }

    @Test
    fun `the child-facing words`() {
        assertEquals(
            "You have used most of today's mobile data (40 of 50 MB). Save the rest for what matters.",
            DataWarningText.text(DataWarning(DataWarning.Kind.WARN_80, 40.7, 50.0)),
        )
        assertEquals(
            "Today's mobile data is used up. Novrin, calls and text messages still work, and so does Wi-Fi. Ask a parent for more.",
            DataWarningText.text(DataWarning(DataWarning.Kind.DAILY_LIMIT, 50.2, 50.0)),
        )
        assertEquals(
            "YouTube has used all of its mobile data for today.",
            DataWarningText.text(DataWarning(DataWarning.Kind.PER_APP_LIMIT, 20.0, 20.0, "com.google.android.youtube"), "YouTube"),
        )
    }
}
