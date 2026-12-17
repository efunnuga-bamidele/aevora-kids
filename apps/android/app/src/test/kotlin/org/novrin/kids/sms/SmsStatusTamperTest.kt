package org.novrin.kids.sms

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.kids.rules.Codes
import org.novrin.kids.sms.SmsCommandProcessor.Outcome
import org.novrin.kids.store.QueuedAlert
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
    private val kinds = mutableListOf<SmsKind>()
    private val sms = ParentSms(settings) { to, text, kind -> if (refuse) false else { sent += to to text; kinds += kind; true } }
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
        assertFalse(sms.send(stranger, "hi", SmsKind.STATUS))
        assertFalse(sms.send("08000000001", "hi", SmsKind.ALERT)) // not normalised: not in the list as is
        assertTrue(sms.send(mum, "hi", SmsKind.STATUS))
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
    fun `a tamper alert the radio fails to send is queued again and sent at the next flush`() {
        alerts.raise(TamperKind.BAD_COMMAND_SIGNATURE)
        assertEquals(2, sent.size) // handed to the radio, so out of the queue
        assertEquals(listOf(SmsKind.ALERT, SmsKind.ALERT), kinds)
        assertEquals(emptyList<Pair<String, String>>(), settings.smsAlertQueue)
        val (to, text) = sent[0]
        // The radio reports no service for mum's copy.
        assertTrue(TamperAlerts.onSent(settings, SmsKind.ALERT, to, text, ok = false, raisedAt = t, now = t))
        assertFalse(TamperAlerts.onSent(settings, SmsKind.ALERT, to, text, ok = false, raisedAt = t, now = t)) // never queued twice
        assertFalse(TamperAlerts.onSent(settings, SmsKind.ALERT, sent[1].first, text, ok = true, raisedAt = t, now = t)) // dad's went
        assertEquals(listOf(to to text), settings.smsAlertQueue)
        // The dedup log already holds this kind: a new raise within the hour adds nothing...
        t += 60_000
        alerts.raise(TamperKind.BAD_COMMAND_SIGNATURE)
        assertEquals(listOf(to to text), settings.smsAlertQueue)
        assertEquals(2, sent.size)
        // ...but the failed copy was not used up by it: the next flush sends it.
        alerts.flush()
        assertEquals(to to text, sent.last())
        assertEquals(3, sent.size)
        assertEquals(emptyList<Pair<String, String>>(), settings.smsAlertQueue)
    }

    @Test
    fun `a STATUS reply the radio fails to send is not retried`() {
        assertTrue(processor.process(mum, "NOVRIN STATUS ${code(1)}") is Outcome.Executed)
        assertEquals(listOf(SmsKind.STATUS), kinds)
        assertFalse(TamperAlerts.onSent(settings, SmsKind.STATUS, mum, sent[0].second, ok = false))
        assertFalse(TamperAlerts.onSent(settings, null, mum, sent[0].second, ok = false))
        assertEquals(emptyList<Pair<String, String>>(), settings.smsAlertQueue)
        // A failed alert to a number no longer a parent's is not queued either.
        assertFalse(TamperAlerts.onSent(settings, SmsKind.ALERT, stranger, "x", ok = false))
        assertEquals(emptyList<Pair<String, String>>(), settings.smsAlertQueue)
    }

    @Test
    fun `STATUS over the reply limit never reads the phone's state`() {
        var reads = 0
        val counting = SmsCommandProcessor(settings, RecordingActions(), { t }, sms, { reads++; snapshot }, alerts)
        counting.process(mum, "NOVRIN STATUS ${code(1)}")
        counting.process(mum, "NOVRIN STATUS ${code(2)}") // within the minute: refused before the snapshot
        assertEquals(1, reads)
        assertEquals(1, sent.size)
    }

    @Test
    fun `SMS text keeps only the GSM basic characters, none that need an escape`() {
        assertEquals("ab", SmsText.clean("a[]{}\\^~|\u20ac`b"))
        assertEquals("Caf\u00e9 \u00a35 @_\$! ok?", SmsText.clean("Caf\u00e9 \u00a35 @_\$! ok?"))
        assertEquals("ab", SmsText.clean("a\nb\r\t\u001b"))
        assertEquals("ab", SmsText.clean("a\uD83D\uDE00b")) // emoji
        assertEquals(SmsText.MAX, SmsText.clean("\u00e9".repeat(500)).length)
    }

    @Test
    fun `no service means the SMS is not handed to the radio`() {
        assertTrue(SmsService.canTry(airplaneMode = false, anySimReady = true))
        assertFalse(SmsService.canTry(airplaneMode = true, anySimReady = true))
        assertFalse(SmsService.canTry(airplaneMode = false, anySimReady = false))
    }

    @Test
    fun `a queued alert older than 24 hours is dropped and never sent`() {
        refuse = true
        alerts.raise(TamperKind.BAD_COMMAND_SIGNATURE)
        assertEquals(2, settings.smsAlertQueue.size)
        refuse = false
        t += SmsLimits.DAY_MS + 1
        alerts.flush()
        assertEquals(emptyList<Pair<String, String>>(), sent)
        assertEquals(emptyList<Pair<String, String>>(), settings.smsAlertQueue)
    }

    @Test
    fun `an alert sent late carries the local time it was raised, within one SMS`() {
        refuse = true
        alerts.raise(TamperKind.BAD_COMMAND_SIGNATURE) // 1_800_000_000_000 is 09:00 in Lagos
        refuse = false
        t += 3 * 60 * 60_000L
        alerts.flush()
        val base = "Novrin: phone SM-A055F refused a cloud command with a bad signature. Someone may be tampering."
        assertEquals(setOf(mum to "$base (at 09:00)", dad to "$base (at 09:00)"), sent.toSet())
        assertTrue(sent.all { it.second.length <= SmsText.MAX && SmsText.clean(it.second) == it.second })
        val long = "x".repeat(SmsText.MAX)
        val late = TamperAlerts.lateText(long, t - 3_600_000L, t)
        assertEquals(SmsText.MAX, late.length)
        assertTrue(late.endsWith(" (at 11:00)"))
    }

    @Test
    fun `an alert sent within 15 minutes is unchanged`() {
        refuse = true
        alerts.raise(TamperKind.BAD_COMMAND_SIGNATURE)
        refuse = false
        t += 15 * 60_000L
        alerts.flush()
        assertEquals(2, sent.size)
        assertTrue(sent.none { it.second.contains("(at ") })
        assertEquals("abc", TamperAlerts.lateText("abc", t, t + 15 * 60_000L))
    }

    @Test
    fun `a failed late send keeps its first raise time and is requeued without a doubled time`() {
        refuse = true
        alerts.raise(TamperKind.BAD_COMMAND_SIGNATURE)
        refuse = false
        val raised = t
        t += 60 * 60_000L
        alerts.flush()
        val (to, late) = sent[0]
        assertTrue(late.endsWith(" (at 09:00)"))
        assertTrue(TamperAlerts.onSent(settings, SmsKind.ALERT, to, late, ok = false, raisedAt = raised, now = t))
        assertEquals(raised, settings.smsAlertEntries.single().raisedAt)
        assertFalse(settings.smsAlertEntries.single().text.contains("(at "))
        // Past 24 hours since it was raised, a late failure report is not queued again.
        assertFalse(TamperAlerts.onSent(settings, SmsKind.ALERT, to, late, ok = false, raisedAt = raised, now = raised + SmsLimits.DAY_MS + 1))
    }

    @Test
    fun `queue entries stored without a time are dropped`() {
        val store = MemoryStore()
        val s = Settings(store).apply { parentNumbers = setOf(mum) }
        s.smsAlertEntries = listOf(QueuedAlert(mum, "new", 5L))
        store.put("sms_alert_queue", "$mum\told text\n$mum\tnew\t5")
        assertEquals(listOf(QueuedAlert(mum, "new", 5L)), s.smsAlertEntries)
        assertEquals(listOf(mum to "new"), s.smsAlertQueue)
    }

    @Test
    fun `without a label the alert names this phone`() {
        assertEquals("Novrin: 5 wrong command codes on this phone. Codes paused 10 min.", TamperAlerts(settings, sms).text(TamperKind.WRONG_CODES))
    }
}
