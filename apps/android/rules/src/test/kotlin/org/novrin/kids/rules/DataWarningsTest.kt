package org.novrin.kids.rules

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** SHARED_RULES.md 3.4. 2027-03-10 is a Wednesday. Kept here, not in shared/test-vectors: Windows has no warnings yet. */
class DataWarningsTest {
    private val daily = DataRule(DataRule.Kind.DAILY, limitMb = 50.0)

    private fun input(
        todayMb: Double,
        rules: List<DataRule> = listOf(daily),
        date: String = "2027-03-10",
        bonus: Double = 0.0,
        byApp: Map<String, Double> = mapOf("com.game" to todayMb),
        week: Double? = null,
        month: Double? = null,
        dataOff: Boolean = false,
    ) = DataInput(rules, "", date, "12:00", strict = false, dataOff = dataOff, bonusTodayMb = bonus,
        todayByAppMb = byApp, weekTotalMb = week, monthTotalMb = month)

    private fun kinds(c: DataWarningCheck) = c.warnings.map { it.kind }

    @Test
    fun `below 80 percent nothing, crossing 80 percent warns once`() {
        val below = DataWarnings.check(input(39.9), emptySet())
        assertEquals(emptyList<DataWarning>(), below.warnings)
        val crossed = DataWarnings.check(input(41.0), below.given)
        assertEquals(listOf(DataWarning(DataWarning.Kind.WARN_80, 41.0, 50.0)), crossed.warnings)
        assertEquals(emptyList<DataWarning>(), DataWarnings.check(input(45.0), crossed.given).warnings)
    }

    @Test
    fun `exactly 80 percent warns`() {
        assertEquals(listOf(DataWarning.Kind.WARN_80), kinds(DataWarnings.check(input(40.0), emptySet())))
    }

    @Test
    fun `no limit for today gives no warning`() {
        assertEquals(emptyList<DataWarning>(), DataWarnings.check(input(500.0, rules = emptyList()), emptySet()).warnings)
        val saturdayOnly = listOf(DataRule(DataRule.Kind.WEEKDAY, weekday = 6, limitMb = 50.0))
        assertEquals(emptyList<DataWarning>(), DataWarnings.check(input(45.0, rules = saturdayOnly), emptySet()).warnings)
    }

    @Test
    fun `a zero limit gives no warning`() {
        val none = listOf(DataRule(DataRule.Kind.DAILY, limitMb = 0.0), DataRule(DataRule.Kind.PER_APP, app = "com.game", limitMb = 0.0))
        assertEquals(emptyList<DataWarning>(), DataWarnings.check(input(0.0, rules = none), emptySet()).warnings)
    }

    @Test
    fun `today's limit follows date, then weekday, then daily rule`() {
        val rules = listOf(daily, DataRule(DataRule.Kind.WEEKDAY, weekday = 3, limitMb = 100.0),
            DataRule(DataRule.Kind.DATE, onDate = "2027-03-10", limitMb = 200.0))
        assertEquals(emptyList<DataWarning>(), DataWarnings.check(input(100.0, rules = rules), emptySet()).warnings)
        assertEquals(listOf(DataWarning(DataWarning.Kind.WARN_80, 160.0, 200.0)),
            DataWarnings.check(input(160.0, rules = rules), emptySet()).warnings)
    }

    @Test
    fun `a bonus given before 80 percent moves the threshold`() {
        assertEquals(emptyList<DataWarning>(), DataWarnings.check(input(41.0, bonus = 50.0), emptySet()).warnings)
        assertEquals(listOf(DataWarning(DataWarning.Kind.WARN_80, 80.0, 100.0)),
            DataWarnings.check(input(80.0, bonus = 50.0), emptySet()).warnings)
    }

    @Test
    fun `a bonus raising the limit after a warning does not warn again the same day`() {
        val warned = DataWarnings.check(input(41.0), emptySet())
        assertEquals(listOf(DataWarning.Kind.WARN_80), kinds(warned))
        val raised = DataWarnings.check(input(41.0, bonus = 50.0), warned.given)
        assertEquals(emptyList<DataWarning>(), raised.warnings)
        assertEquals(emptyList<DataWarning>(), DataWarnings.check(input(85.0, bonus = 50.0), raised.given).warnings)
    }

    @Test
    fun `a new day resets the warnings`() {
        val warned = DataWarnings.check(input(41.0), emptySet())
        val usedUp = DataWarnings.check(input(50.0), warned.given)
        assertEquals(listOf(DataWarning.Kind.DAILY_LIMIT), kinds(usedUp))
        val nextDay = DataWarnings.check(input(41.0, date = "2027-03-11"), usedUp.given)
        assertEquals(listOf(DataWarning.Kind.WARN_80), kinds(nextDay))
        assertEquals(setOf("warn_80|2027-03-11"), nextDay.given)
    }

    @Test
    fun `today's limit reached is given once per day, and no 80 percent warning after it`() {
        val usedUp = DataWarnings.check(input(52.0), emptySet())
        assertEquals(listOf(DataWarning(DataWarning.Kind.DAILY_LIMIT, 52.0, 50.0)), usedUp.warnings)
        assertEquals(emptyList<DataWarning>(), DataWarnings.check(input(60.0), usedUp.given).warnings)
        // A bonus lifts the block, then the higher limit is reached: still once per day.
        val lifted = DataWarnings.check(input(60.0, bonus = 20.0), usedUp.given)
        assertEquals(emptyList<DataWarning>(), lifted.warnings)
        assertEquals(emptyList<DataWarning>(), DataWarnings.check(input(70.0, bonus = 20.0), lifted.given).warnings)
    }

    @Test
    fun `per-app limit reached once per app per day`() {
        val rules = listOf(DataRule(DataRule.Kind.PER_APP, app = "com.video", limitMb = 20.0),
            DataRule(DataRule.Kind.PER_APP, app = "com.game", limitMb = 30.0))
        val byApp = mapOf("com.video" to 20.0, "com.game" to 10.0)
        val first = DataWarnings.check(input(0.0, rules = rules, byApp = byApp), emptySet())
        assertEquals(listOf(DataWarning(DataWarning.Kind.PER_APP_LIMIT, 20.0, 20.0, "com.video")), first.warnings)
        val again = DataWarnings.check(input(0.0, rules = rules, byApp = byApp + ("com.game" to 31.0)), first.given)
        assertEquals(listOf(DataWarning(DataWarning.Kind.PER_APP_LIMIT, 31.0, 30.0, "com.game")), again.warnings)
        assertEquals(emptyList<DataWarning>(), DataWarnings.check(input(0.0, rules = rules, byApp = byApp + ("com.game" to 31.0)), again.given).warnings)
        val tomorrow = DataWarnings.check(input(0.0, rules = rules, byApp = byApp, date = "2027-03-11"), again.given)
        assertEquals(listOf(DataWarning.Kind.PER_APP_LIMIT), kinds(tomorrow))
    }

    @Test
    fun `weekly limit reached once per Monday-to-Sunday week, monthly once per month`() {
        val rules = listOf(DataRule(DataRule.Kind.WEEKLY, limitMb = 300.0), DataRule(DataRule.Kind.MONTHLY, limitMb = 1000.0))
        val wed = DataWarnings.check(input(0.0, rules = rules, week = 300.0, month = 1000.0), emptySet())
        assertEquals(listOf(DataWarning.Kind.WEEKLY_LIMIT, DataWarning.Kind.MONTHLY_LIMIT), kinds(wed))
        assertEquals(setOf("weekly_limit|2027-03-08", "monthly_limit|2027-03"), wed.given)
        val sun = DataWarnings.check(input(0.0, rules = rules, date = "2027-03-14", week = 350.0, month = 1050.0), wed.given)
        assertEquals(emptyList<DataWarning>(), sun.warnings)
        val mon = DataWarnings.check(input(0.0, rules = rules, date = "2027-03-15", week = 300.0, month = 1100.0), sun.given)
        assertEquals(listOf(DataWarning.Kind.WEEKLY_LIMIT), kinds(mon))
        val april = DataWarnings.check(input(0.0, rules = rules, date = "2027-04-01", week = 0.0, month = 1000.0), mon.given)
        assertEquals(listOf(DataWarning.Kind.MONTHLY_LIMIT), kinds(april))
    }

    @Test
    fun `nothing while data is switched off, and nothing is marked given`() {
        val off = DataWarnings.check(input(50.0, dataOff = true), emptySet())
        assertEquals(emptyList<DataWarning>(), off.warnings)
        assertEquals(emptySet<String>(), off.given)
    }

    @Test
    fun `today's limit is shared with the decision`() {
        assertEquals(70.0, DataLimits.todayLimitMb(input(0.0, bonus = 20.0)))
        assertEquals(null, DataLimits.todayLimitMb(input(0.0, rules = emptyList(), bonus = 20.0)))
    }
}
