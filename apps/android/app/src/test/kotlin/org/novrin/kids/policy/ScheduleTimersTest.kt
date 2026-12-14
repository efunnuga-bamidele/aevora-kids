package org.novrin.kids.policy

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.novrin.kids.data.DataDecisions
import org.novrin.kids.rules.ScheduleMode
import org.novrin.kids.store.Settings
import org.novrin.kids.sync.Clock
import org.novrin.kids.testing.FakeGateway
import org.novrin.kids.testing.MemoryStore
import java.time.LocalDate
import java.time.LocalDateTime

/** The schedule's timing on the phone: usage measured, the boundary alarm, and the fun-time tick. */
class ScheduleTimersTest {
    private val settings = Settings(MemoryStore()).apply { cacheRules("rule_set", RULES) }
    private val dpm = FakeGateway(isDeviceOwner = true)
    private var now: LocalDateTime = MONDAY.atTime(10, 0)
    private val clock = Clock { millis(now) }
    private val alarms = mutableListOf<Long>()
    private val alarm = object : BoundaryAlarm {
        override fun setAt(epochMillis: Long) { alarms += epochMillis }
    }
    private var events: List<ForegroundEvent>? = emptyList()
    private val policy = PolicyManager(dpm, settings, clock, { }, usage = { _, _ -> events }) { ScheduleAlarm.arm(it, alarm) }

    private fun millis(t: LocalDateTime) = t.atZone(DataDecisions.LAGOS).toInstant().toEpochMilli()

    @Test
    fun `each evaluation arms the alarm at the next boundary, and the alarm's own evaluation re-arms it`() {
        assertEquals(MONDAY.atTime(14, 0), policy.applySchedule()!!.nextBoundary)
        assertEquals(listOf(millis(MONDAY.atTime(14, 0))), alarms)

        now = MONDAY.atTime(14, 0) // the alarm fires
        policy.applySchedule()
        assertEquals(millis(MONDAY.atTime(21, 0)), alarms.last())

        now = MONDAY.atTime(21, 0)
        policy.applySchedule()
        assertEquals(millis(MONDAY.plusDays(1).atStartOfDay()), alarms.last()) // midnight resets fun time
    }

    @Test
    fun `nothing is armed when not Device Owner`() {
        dpm.isDeviceOwner = false
        assertNull(policy.applySchedule())
        assertEquals(emptyList<Long>(), alarms)
    }

    @Test
    fun `usage is measured from Lagos midnight before each evaluation, and fun time running out blocks fun apps`() {
        now = MONDAY.atTime(16, 0)
        events = listOf(ForegroundEvent("com.game", millis(MONDAY.atTime(15, 0)), resumed = true))
        val status = policy.applySchedule()!!
        assertEquals(60, settings.funMinutesUsed(MONDAY))
        assertEquals(0, status.funMinutesLeft)
        assertEquals(setOf("com.game"), dpm.suspended)
    }

    @Test
    fun `unreadable usage keeps the last measure`() {
        now = MONDAY.atTime(16, 0)
        settings.setFunMinutesUsed(MONDAY, 25)
        events = null
        assertEquals(35, policy.applySchedule()!!.funMinutesLeft)
        assertEquals(25, settings.funMinutesUsed(MONDAY))
    }

    private class FakeScheduler : TickScheduler {
        var pending: Long? = null
        override fun schedule(delayMillis: Long) { pending = delayMillis }
        override fun cancel() { pending = null }
    }

    private fun free(left: Int) = ScheduleStatus(ScheduleMode.FREE, left, MONDAY.atTime(21, 0))

    @Test
    fun `the tick runs only with the screen on and fun minutes left in free time`() {
        val s = FakeScheduler()
        val ticker = FunTicker(s)

        ticker.applied(free(35))
        assertNull(s.pending) // screen off
        ticker.screen(true, 0L)
        assertEquals(0L, s.pending) // re-measured at once
        ticker.applied(free(35))
        assertEquals(34 * 60_000L, s.pending)
        ticker.applied(free(1))
        assertEquals(60_000L, s.pending)
        ticker.applied(free(0))
        assertNull(s.pending)
        ticker.applied(ScheduleStatus(ScheduleMode.SCHOOL, 35, MONDAY.atTime(14, 0)))
        assertNull(s.pending)
        ticker.applied(free(10))
        ticker.screen(false, 0L)
        assertNull(s.pending)
        ticker.applied(free(10))
        assertNull(s.pending)
    }

    @Test
    fun `screen on re-evaluates at most once a minute unless a command or new rules changed the state, and unlimited fun never ticks`() {
        val s = FakeScheduler()
        val ticker = FunTicker(s)
        ticker.screen(true, 0L)
        assertEquals(0L, s.pending)
        ticker.applied(free(35))
        ticker.screen(false, 10_000L)
        ticker.screen(true, 20_000L)
        assertEquals(34 * 60_000L, s.pending) // throttled: the tick due is re-armed, no re-evaluation
        ticker.applied(free(50)) // a BONUS
        ticker.screen(false, 30_000L)
        ticker.screen(true, 40_000L)
        assertEquals(0L, s.pending)
        ticker.applied(free(50))
        ticker.screen(true, 100_001L)
        assertEquals(0L, s.pending) // a minute on
        ticker.applied(ScheduleStatus(ScheduleMode.FREE, null, MONDAY.atTime(21, 0)))
        assertNull(s.pending)
    }

    private companion object {
        val MONDAY: LocalDate = LocalDate.of(2027, 3, 8)
        const val RULES = """[{"modes":{"slots":[
            {"kind":"school","days":[1,2,3,4,5],"from":"08:00","to":"14:00"},
            {"kind":"bedtime","days":[1,2,3,4,5,6,7],"from":"21:00","to":"06:00"}]},
            "app_categories":{"com.video":"study"},"daily_caps":{"fun_school_day":60,"fun_weekend":120}}]"""
    }
}
