package org.novrin.kids.policy

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.kids.data.DataDecisions
import org.novrin.kids.rules.ScheduleMode
import org.novrin.kids.rules.Schedules
import org.novrin.kids.store.Settings
import org.novrin.kids.sync.Clock
import org.novrin.kids.testing.FakeGateway
import org.novrin.kids.testing.MemoryStore
import java.time.LocalDateTime

/** SHARED_RULES.md 4 enforced on the phone: [PolicyManager.applySchedule] and the commands that change its state. */
class ScheduleEnforcementTest {
    private val settings = Settings(MemoryStore()).apply {
        hotpSecret = ByteArray(20)
        cacheRules("rule_set", RULES)
    }
    private val dpm = FakeGateway(isDeviceOwner = true).apply { launchable = launchable + "com.android.settings" }
    private var now: LocalDateTime = MONDAY.atTime(10, 0)
    private val policy = PolicyManager(dpm, settings, Clock { now.atZone(DataDecisions.LAGOS).toInstant().toEpochMilli() }, { })

    @Test
    fun `a school slot suspends fun apps but not study ones, and never the apps NeverTouch protects`() {
        val status = policy.applySchedule()!!

        assertEquals(ScheduleMode.SCHOOL, status.mode)
        assertEquals(setOf("com.game"), dpm.suspended)
        assertEquals(setOf("com.game"), settings.scheduleSuspended)
        // Categorised blocked, yet this app, the dialer and Settings are never suspended.
        for (p in listOf("org.novrin.kids", "com.dialer", "com.android.settings")) assertFalse(p in dpm.suspended, p)
    }

    @Test
    fun `fun time used up suspends fun apps, a bonus lifts it, and the next Lagos day starts afresh`() {
        now = MONDAY.atTime(15, 0)
        settings.setFunMinutesUsed(MONDAY, 60)
        assertEquals(0, policy.applySchedule()!!.funMinutesLeft)
        assertEquals(setOf("com.game"), dpm.suspended)

        policy.addBonus(15)
        assertEquals(emptySet<String>(), dpm.suspended)
        assertEquals(15, policy.applySchedule()!!.funMinutesLeft)

        settings.setFunMinutesUsed(MONDAY, 75)
        policy.applySchedule()
        assertEquals(setOf("com.game"), dpm.suspended)

        now = MONDAY.plusDays(1).atTime(15, 0)
        val status = policy.applySchedule()!!
        assertEquals(emptySet<String>(), dpm.suspended)
        assertEquals(60, status.funMinutesLeft)
        assertEquals(0, settings.funBonusMinutes(MONDAY.plusDays(1)))
    }

    @Test
    fun `BEDTIME lasts until the bedtime slot ends, ends by itself then, and UNLOCK ends it at once`() {
        now = MONDAY.atTime(19, 0)
        policy.startBedtime()
        assertEquals(MONDAY.plusDays(1).atTime(6, 0), settings.bedtimeUntil)
        assertEquals(setOf("com.game", "com.video"), dpm.suspended)
        assertEquals(1, dpm.lockCount)

        now = MONDAY.plusDays(1).atTime(6, 0)
        assertEquals(ScheduleMode.FREE, policy.applySchedule()!!.mode)
        assertNull(settings.bedtimeUntil)
        assertEquals(emptySet<String>(), dpm.suspended)

        now = MONDAY.plusDays(1).atTime(19, 0)
        policy.startBedtime()
        assertEquals(setOf("com.game", "com.video"), dpm.suspended)
        policy.unlock()
        assertNull(settings.bedtimeUntil)
        assertEquals(emptySet<String>(), dpm.suspended)
    }

    @Test
    fun `UNLOCK leaves schedule-blocked and parent-off apps suspended, and the schedule lifting leaves LOCK's`() {
        settings.cacheRules("rule_set", RULES.replace("\"daily_caps\"", "\"device_controls\":{\"apps\":{\"com.video\":\"off\"}},\"daily_caps\""))
        policy.applyProtections()
        assertEquals(setOf("com.game", "com.video"), dpm.suspended)

        policy.lock()
        policy.unlock()
        assertEquals(setOf("com.game", "com.video"), dpm.suspended)

        policy.lock()
        now = MONDAY.atTime(15, 0) // school is over and fun time is left: the schedule lets go of com.game
        policy.applySchedule()
        assertEquals(emptySet<String>(), settings.scheduleSuspended)
        assertTrue("com.game" in dpm.suspended)
    }

    @Test
    fun `the next boundary is the earliest of the slot end, bedtime end, next slot start and Lagos midnight`() {
        val rules = Schedules.parse(RULES.removeSurrounding("[", "]"))
        assertEquals(MONDAY.atTime(14, 0), ScheduleTiming.nextBoundary(rules, null, MONDAY.atTime(10, 0)))
        assertEquals(MONDAY.atTime(21, 0), ScheduleTiming.nextBoundary(rules, null, MONDAY.atTime(15, 0)))
        assertEquals(MONDAY.atTime(16, 0), ScheduleTiming.nextBoundary(rules, MONDAY.atTime(16, 0), MONDAY.atTime(15, 0)))
        assertEquals(MONDAY.plusDays(1).atStartOfDay(), ScheduleTiming.nextBoundary(rules, null, MONDAY.atTime(22, 0)))
        assertEquals(MONDAY.plusDays(1).atTime(6, 0), ScheduleTiming.nextBoundary(rules, null, MONDAY.plusDays(1).atTime(0, 0)))
    }

    @Test
    fun `release lifts the schedule's suspensions and forgets bedtime, bonus and usage`() {
        now = MONDAY.atTime(19, 0)
        policy.addBonus(30)
        settings.setFunMinutesUsed(MONDAY, 10)
        policy.startBedtime()
        assertEquals(setOf("com.game", "com.video"), settings.scheduleSuspended)

        policy.release()

        assertEquals(emptySet<String>(), dpm.suspended)
        assertEquals(emptySet<String>(), settings.scheduleSuspended)
        assertNull(settings.bedtimeUntil)
        assertEquals(0, settings.funBonusMinutes(MONDAY))
        assertEquals(0, settings.funMinutesUsed(MONDAY))
    }

    private companion object {
        val MONDAY: java.time.LocalDate = java.time.LocalDate.of(2027, 3, 8)
        const val RULES = """[{"modes":{"slots":[
            {"kind":"school","days":[1,2,3,4,5],"from":"08:00","to":"14:00"},
            {"kind":"bedtime","days":[1,2,3,4,5,6,7],"from":"21:00","to":"06:00"}]},
            "app_categories":{"com.video":"study","com.dialer":"blocked","org.novrin.kids":"blocked","com.android.settings":"blocked"},
            "daily_caps":{"fun_school_day":60,"fun_weekend":120}}]"""
    }
}
