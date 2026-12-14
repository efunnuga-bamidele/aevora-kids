package org.novrin.kids.policy

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.novrin.kids.rules.AppCategory

/** SHARED_RULES.md 4.1 fun minutes used, from the phone's foreground events. */
class FunUsageTest {
    private val midnight = 1_000_000_000_000L
    private fun at(minutes: Int) = midnight + minutes * 60_000L
    private fun on(pkg: String, m: Int) = ForegroundEvent(pkg, at(m), resumed = true)
    private fun off(pkg: String, m: Int) = ForegroundEvent(pkg, at(m), resumed = false)
    private val categories = mapOf("com.video" to AppCategory.STUDY, "com.chat" to AppCategory.ALWAYS)
    private fun used(events: List<ForegroundEvent>, now: Int) =
        FunUsage.minutesUsed(events, midnight, at(now), categories) { it == "com.dialer" }

    @Test
    fun `resumed and paused pairs of an unlisted app add up`() {
        assertEquals(15, used(listOf(on("com.game", 60), off("com.game", 70), on("com.game", 100), off("com.game", 105)), now = 200))
    }

    @Test
    fun `an app still in front counts up to now, rounded down to whole minutes`() {
        val events = listOf(on("com.game", 60), off("com.game", 70), on("com.game", 100))
        assertEquals(30, used(events, now = 120))
        assertEquals(30, FunUsage.minutesUsed(events, midnight, at(120) + 59_000L, categories) { false })
    }

    @Test
    fun `time before midnight is not counted, whether the resume is seen or not`() {
        // Resumed at 23:50 and paused at 00:10: only the 10 minutes after midnight are today's.
        assertEquals(10, used(listOf(on("com.game", -10), off("com.game", 10)), now = 60))
        // The query starts at midnight, so only the pause is seen: counted from midnight.
        assertEquals(10, used(listOf(off("com.game", 10)), now = 60))
        // In front since before midnight with no event yet: not known, not counted.
        assertEquals(0, used(emptyList(), now = 60))
    }

    @Test
    fun `always-allowed apps are never counted, even with no category`() {
        assertEquals(0, used(listOf(on("com.dialer", 0), off("com.dialer", 50)), now = 60))
        assertEquals(5, used(listOf(on("com.dialer", 0), off("com.dialer", 50), on("com.game", 50), off("com.game", 55)), now = 60))
    }

    @Test
    fun `study, always and blocked apps are not fun, unlisted ones are`() {
        val events = listOf(
            on("com.video", 0), off("com.video", 20), on("com.chat", 20), off("com.chat", 30),
            on("com.new.game", 30), off("com.new.game", 42),
        )
        assertEquals(12, used(events, now = 60))
    }

    @Test
    fun `two fun apps side by side count the shared time once`() {
        assertEquals(20, used(listOf(on("com.game", 0), on("com.tube", 5), off("com.game", 15), off("com.tube", 20)), now = 60))
    }
}
