package org.novrin.kids.sms

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.kids.rules.Codes
import org.novrin.kids.sms.SmsCommandProcessor.Outcome
import org.novrin.kids.store.Settings
import org.novrin.kids.testing.MemoryStore
import org.novrin.kids.testing.RecordingActions

class SmsStatusTamperTest {
    private val secret = "12345678901234567890".toByteArray(Charsets.US_ASCII)
    private val mum = "+2348000000001"
    private val dad = "+2348000000002"
    private val stranger = "+2348000000009"
    private val settings = Settings(MemoryStore()).apply { parentNumbers = setOf(mum, dad); hotpSecret = secret }
    private val sent = mutableListOf<Pair<String, String>>()
    private var refuse = false
    private val sms = ParentSms(settings) { to, text -> if (refuse) false else { sent += to to text; true } }
    private var t = 1_800_000_000_000L
    private val snapshot = StatusSnapshot(
        locked = true, bedtime = false, funMinutesUsed = 20, funMinutesLeft = 40, dataOff = false, mobileMbToday = 35,
        battery = 80, isProtected = true, lastSyncMillis = 1_800_000_000_000L,
    )
    private val alerts = TamperAlerts(settings, sms, { t }, "SM-A055F")
    private val processor = SmsCommandProcessor(settings, RecordingActions(), { t }, sms, { snapshot }, alerts)

    private fun code(c: Long) = Codes.hotp(secret, c)

    @Test
    fun `status text is one plain ASCII SMS with every field`() {
        val text = StatusText.build(snapshot)
        // 1_800_000_000_000 is 2027-01-15T08:00Z, 09:00 in Lagos.
        assertEquals("Novrin: LOCKED. Fun 20 min used, 40 left. Data ON, 35 MB today. Battery 80%. Protected yes. Synced 09:00", text)
        val worst = StatusText.build(StatusSnapshot(false, true, 99999, 99999, true, Long.MAX_VALUE, null, null, 0L))
        assertTrue(worst.length <= SmsText.MAX)
        assertTrue(worst.all { it in ' '..'~' })
        assertTrue(worst.startsWith("Novrin: BEDTIME.") && worst.contains("Data OFF") && worst.contains("Never synced"))
        assertEquals("ok", SmsText.clean("o\u2713k"))
        assertEquals(SmsText.MAX, SmsText.clean("x".repeat(500)).length)
    }

    @Test
    fun `STATUS with a valid code replies to that parent only, rate limited`() {
        assertTrue(processor.process("08000000001", "NOVRIN STATUS ${code(1)}") is Outcome.Executed)
        assertEquals(listOf(mum to StatusText.build(snapshot)), sent)
        t += 30_000 // under a minute later: no second reply
        processor.process(dad, "NOVRIN STATUS ${code(2)}")
        assertEquals(1, sent.size)
        t += 31_000
        processor.process(dad, "NOVRIN STATUS ${code(3)}")
        assertEquals(dad, sent.last().first)
    }

    @Test
    fun `no reply without a valid code or from a stranger`() {
        processor.process(mum, "NOVRIN STATUS 000000")
        processor.process(stranger, "NOVRIN STATUS ${code(1)}")
        assertEquals(emptyList<Pair<String, String>>(), sent)
    }

    @Test
    fun `ParentSms never sends to a number that is not a parent's`() {
        assertFalse(sms.send(stranger, "hi"))
        assertFalse(sms.send("08000000001", "hi")) // not normalised: not in the list as is
        assertTrue(sms.send(mum, "hi"))
        assertEquals(listOf(mum to "hi"), sent)
    }

    @Test
    fun `reply limit is one a minute and 20 a day`() {
        assertTrue(SmsLimits.replyAllowed(emptyList(), t))
        assertFalse(SmsLimits.replyAllowed(listOf(t - 59_000), t))
        assertTrue(SmsLimits.replyAllowed(listOf(t - 60_000), t))
        val twenty = (1..20).map { t - it * 3_600_000L / 2 }
        assertFalse(SmsLimits.replyAllowed(twenty, t))
        assertTrue(SmsLimits.replyAllowed(twenty.drop(1) + (t - SmsLimits.DAY_MS), t))
        // A clock set back more than a day forgets the future times.
        assertTrue(SmsLimits.replyAllowed(listOf(t + 2 * SmsLimits.DAY_MS), t))
    }

    @Test
    fun `five wrong codes in ten minutes pause codes for ten minutes and alert every parent once`() {
        repeat(4) { assertEquals(Outcome.RejectedCode, processor.process(mum, "NOVRIN LOCK 000000")); t += 60_000 }
        assertEquals(emptyList<Pair<String, String>>(), sent)
        assertEquals(Outcome.RejectedCode, processor.process(mum, "NOVRIN LOCK 000000"))
        val text = "Novrin: 5 wrong command codes on phone SM-A055F. Codes paused 10 min."
        assertEquals(setOf(mum to text, dad to text), sent.toSet())
        // Paused: even the right code is refused and not used up.
        assertEquals(Outcome.RejectedCodesPaused, processor.process(mum, "NOVRIN LOCK ${code(1)}"))
        assertEquals(0L, settings.hotpLastUsed)
        t += SmsLimits.CODE_PAUSE_MS
        assertTrue(processor.process(mum, "NOVRIN LOCK ${code(1)}") is Outcome.Executed)
        // Five more wrong ones within the hour: paused again, but no second alert of that kind.
        repeat(5) { processor.process(mum, "NOVRIN LOCK 000000") }
        assertEquals(2, sent.size)
        assertTrue(SmsLimits.codesPaused(settings.codesPausedUntil, t))
    }

    @Test
    fun `wrong codes spread over more than ten minutes never pause`() {
        repeat(10) { processor.process(mum, "NOVRIN LOCK 000000"); t += 3 * 60_000 }
        assertEquals(0L, settings.codesPausedUntil)
        assertEquals(emptyList<Pair<String, String>>(), sent)
    }

    @Test
    fun `alerts are deduplicated per kind per hour and capped per day`() {
        val log = mutableListOf<Pair<String, Long>>()
        assertTrue(SmsLimits.alertAllowed(log, "A", t))
        log += "A" to t
        assertFalse(SmsLimits.alertAllowed(log, "A", t + 59 * 60_000))
        assertTrue(SmsLimits.alertAllowed(log, "B", t + 1))
        assertTrue(SmsLimits.alertAllowed(log, "A", t + 60 * 60_000))
        val ten = (1..10).map { "K$it" to t - it * 1000L }
        assertFalse(SmsLimits.alertAllowed(ten, "NEW", t))
    }

    @Test
    fun `an alert the phone cannot send is queued and sent on the next flush`() {
        refuse = true
        alerts.raise(TamperKind.BAD_COMMAND_SIGNATURE)
        assertEquals(2, settings.smsAlertQueue.size)
        assertEquals(emptyList<Pair<String, String>>(), sent)
        refuse = false
        settings.parentNumbers = setOf(mum) // dad removed meanwhile: his copy is dropped, never sent
        alerts.flush()
        assertEquals(listOf(mum to "Novrin: phone SM-A055F refused a cloud command with a bad signature. Someone may be tampering."), sent)
        assertEquals(emptyList<Pair<String, String>>(), settings.smsAlertQueue)
        alerts.raise(TamperKind.BAD_COMMAND_SIGNATURE) // within the hour: deduplicated
        assertEquals(1, sent.size)
    }

    @Test
    fun `without a label the alert names this phone`() {
        assertEquals("Novrin: 5 wrong command codes on this phone. Codes paused 10 min.", TamperAlerts(settings, sms).text(TamperKind.WRONG_CODES))
    }
}
