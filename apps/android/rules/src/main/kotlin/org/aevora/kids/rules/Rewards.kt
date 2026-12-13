package org.aevora.kids.rules

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** SHARED_RULES.md section 2: earned fun time, spending and rollover. */
object Rewards {
    const val PASS_MARK = 60
    const val DEFAULT_EARN_RATE = 0.5
    const val DEFAULT_ROLLOVER_CAP = 60

    fun earnedMinutes(activeMinutes: Int, quizScore: Int?, earnRate: Double = DEFAULT_EARN_RATE): Int {
        if (quizScore == null || quizScore < PASS_MARK) return 0
        return floor(activeMinutes * earnRate + 1e-9).toInt()
    }

    fun spendAllowed(usedToday: Int, dailyCap: Int, requested: Int, balance: Int, bedtime: Boolean): Int {
        if (bedtime) return 0
        return max(0, min(requested, min(dailyCap - usedToday, balance)))
    }

    fun rolloverExpired(balance: Int, rolloverCap: Int = DEFAULT_ROLLOVER_CAP): Int = max(0, balance - rolloverCap)
}
