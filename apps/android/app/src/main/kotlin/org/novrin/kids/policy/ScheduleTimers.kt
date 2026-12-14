package org.novrin.kids.policy

import org.novrin.kids.data.DataDecisions
import org.novrin.kids.rules.ScheduleMode

/** The one alarm that wakes the phone at the schedule's next boundary ([ScheduleStatus.nextBoundary]). */
interface BoundaryAlarm {
    fun setAt(epochMillis: Long)
}

object ScheduleAlarm {
    /** Arms [alarm] at [status]'s next boundary (Africa/Lagos), replacing the one armed before. */
    fun arm(status: ScheduleStatus, alarm: BoundaryAlarm) =
        alarm.setAt(status.nextBoundary.atZone(DataDecisions.LAGOS).toInstant().toEpochMilli())
}

/** Runs the fun-time tick after a delay; one pending tick at most. */
interface TickScheduler {
    fun schedule(delayMillis: Long)
    fun cancel()
}

/**
 * Keeps fun time from running over: while the screen is on and a fun app could still run out (free mode, fun minutes
 * left), the tick re-measures usage and re-applies the schedule. Usage grows no faster than the clock and is rounded
 * down, so with L minutes left the next check is due in L - 1 minutes (at least 1): the block lands within about a
 * minute of the allowance. Screen off, or nothing that can run out: no tick.
 */
class FunTicker(private val scheduler: TickScheduler) {
    private var screenOn = false
    private var last: ScheduleStatus? = null
    /** When the screen-on re-evaluation last ran (elapsed-realtime millis); null before the first. */
    private var screenEvaluatedAt: Long? = null
    /** An evaluation changed the state since then (a command or new rules): the next screen on re-evaluates at once. */
    private var changed = false

    /**
     * Screen on: tick now (usage may have grown while the ticker slept), at most once per [SCREEN_ON_THROTTLE_MS] unless
     * the state changed meanwhile; otherwise the tick due from the last evaluation is re-armed. Screen off: stop.
     * [nowMillis] is elapsed realtime.
     */
    @Synchronized
    fun screen(on: Boolean, nowMillis: Long) {
        screenOn = on
        if (!on) return scheduler.cancel()
        val recent = screenEvaluatedAt?.let { nowMillis - it in 0 until SCREEN_ON_THROTTLE_MS } == true
        if (recent && !changed) {
            delayMillis(last, true)?.let { scheduler.schedule(it) }
            return
        }
        screenEvaluatedAt = nowMillis
        changed = false
        scheduler.schedule(0L)
    }

    /** Every schedule evaluation reports here; the next tick follows from it. */
    @Synchronized
    fun applied(status: ScheduleStatus?) {
        if (changedBy(last, status)) changed = true
        last = status
        val delay = delayMillis(status, screenOn)
        if (delay == null) scheduler.cancel() else scheduler.schedule(delay)
    }

    /** A change a command or new rules made; usage alone only ever lowers the fun time left. */
    private fun changedBy(old: ScheduleStatus?, new: ScheduleStatus?): Boolean {
        if (old == null || new == null) return false
        if (old.mode != new.mode || old.funMeasured != new.funMeasured) return true
        val (a, b) = old.funMinutesLeft to new.funMinutesLeft
        return if (a == null || b == null) a != b else b > a
    }

    companion object {
        const val SCREEN_ON_THROTTLE_MS = 60_000L

        /** Null (no tick) with the screen off, outside free time, or with fun time unlimited (null) or used up. */
        fun delayMillis(status: ScheduleStatus?, screenOn: Boolean): Long? {
            val left = status?.funMinutesLeft
            if (!screenOn || status?.mode != ScheduleMode.FREE || left == null || left <= 0) return null
            return maxOf(1, left - 1) * 60_000L
        }
    }
}
