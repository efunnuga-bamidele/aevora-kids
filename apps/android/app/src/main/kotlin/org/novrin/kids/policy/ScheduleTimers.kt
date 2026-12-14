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

    /** Screen on: tick now (usage may have grown while the ticker slept). Screen off: stop. */
    @Synchronized
    fun screen(on: Boolean) {
        screenOn = on
        if (on) scheduler.schedule(0L) else scheduler.cancel()
    }

    /** Every schedule evaluation reports here; the next tick follows from it. */
    @Synchronized
    fun applied(status: ScheduleStatus?) {
        last = status
        val delay = delayMillis(status, screenOn)
        if (delay == null) scheduler.cancel() else scheduler.schedule(delay)
    }

    companion object {
        fun delayMillis(status: ScheduleStatus?, screenOn: Boolean): Long? {
            if (!screenOn || status == null || status.mode != ScheduleMode.FREE || status.funMinutesLeft <= 0) return null
            return maxOf(1, status.funMinutesLeft - 1) * 60_000L
        }
    }
}
