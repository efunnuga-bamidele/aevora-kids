package org.novrin.kids.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class EvaluationSchedulerTest {
    private var now = 1_000_000L
    private var evaluations = 0
    /** Delays of the tasks handed to the executor and not yet run. */
    private val queued = mutableListOf<Pair<Long, () -> Unit>>()
    private val scheduler = EvaluationScheduler(5_000L, { now }, { delay, task -> queued += delay to task }) { evaluations++ }

    private fun runQueued() {
        val tasks = queued.toList()
        queued.clear()
        tasks.forEach { it.second() }
    }

    @Test
    fun `capability events with the same transport evaluate once, a transport change evaluates again`() {
        scheduler.onNetwork(NetworkKind.MOBILE)
        runQueued()
        now += 60_000L
        scheduler.onNetwork(NetworkKind.MOBILE) // signal strength changed, still mobile
        runQueued()
        assertEquals(1, evaluations)

        scheduler.onNetwork(NetworkKind.OTHER)
        runQueued()
        assertEquals(2, evaluations)
        now += 60_000L
        scheduler.onNetwork(NetworkKind.NONE)
        runQueued()
        assertEquals(3, evaluations)
    }

    @Test
    fun `requests coalesce into one pending evaluation, at least 5 s after the last one began`() {
        scheduler.request()
        scheduler.request()
        scheduler.onNetwork(NetworkKind.MOBILE)
        assertEquals(listOf(0L), queued.map { it.first })
        runQueued()
        assertEquals(1, evaluations)

        now += 2_000L
        scheduler.request()
        scheduler.request()
        assertEquals(listOf(3_000L), queued.map { it.first })
        runQueued()
        assertEquals(2, evaluations)

        now += 9_000L
        scheduler.request()
        assertEquals(listOf(0L), queued.map { it.first })
    }
}
