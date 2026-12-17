package org.novrin.kids.sms

import org.novrin.kids.rules.Codes
import org.novrin.kids.rules.ParseStatus
import org.novrin.kids.rules.SmsCommand
import org.novrin.kids.sms.SmsCommandProcessor.Outcome
import org.novrin.kids.store.Settings
import org.novrin.kids.testing.MemoryStore
import org.novrin.kids.testing.RecordingActions
import org.novrin.kids.testing.UnreadableStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDate

class SmsCommandProcessorTest {
    private val secret = "12345678901234567890".toByteArray(Charsets.US_ASCII)
    private val parent = "+2348031234567"
    private lateinit var store: MemoryStore
    private lateinit var settings: Settings
    private lateinit var actions: RecordingActions
    private lateinit var processor: SmsCommandProcessor

    @BeforeEach
    fun setUp() {
        store = MemoryStore()
        settings = Settings(store)
        settings.parentNumbers = setOf("08031234567")
        settings.hotpSecret = secret
        actions = RecordingActions()
        processor = SmsCommandProcessor(settings, actions, now = { 1_000L })
    }

    private fun code(counter: Long) = Codes.hotp(secret, counter)

    @Test
    fun `non-parent number is ignored even with a valid code`() {
        val before = store.map.toMap()
        assertEquals(Outcome.IgnoredNotParent, processor.process("+2348099999999", "NOVRIN LOCK ${code(1)}"))
        assertEquals(emptyList<String>(), actions.calls)
        assertEquals(before, store.map, "nothing is stored for a stranger's SMS")
    }

    @Test
    fun `letter sender IDs never match, even if a bad parent number was entered`() {
        settings.parentNumbers = setOf("Mum", "-", "+", "08031234567")
        assertEquals(setOf(parent), settings.parentNumbers)
        for (sender in listOf("Mum", "MTN", "-", "+", "Bank2348031234567")) {
            assertEquals(Outcome.IgnoredNotParent, processor.process(sender, "NOVRIN LOCK ${code(1)}"), sender)
        }
        assertEquals(emptyList<String>(), actions.calls)
        assertEquals(0L, settings.hotpLastUsed)
    }

    @Test
    fun `an unreadable store ignores every SMS without crashing`() {
        val unreadable = SmsCommandProcessor(Settings(UnreadableStore()), actions)
        assertEquals(Outcome.IgnoredStoreUnreadable, unreadable.process(parent, "NOVRIN LOCK ${code(1)}"))
        assertEquals(emptyList<String>(), actions.calls)
    }

    @Test
    fun `parent number matches in any local format and LOCK acts`() {
        val out = processor.process("0803 123 4567", "novrin lock ${code(1)}")
        assertEquals(Outcome.Executed(SmsCommand.LOCK, null), out)
        assertEquals(listOf("lock"), actions.calls)
        assertEquals(1L, settings.hotpLastUsed)
    }

    @Test
    fun `a code cannot be reused, even after the app restarts`() {
        assertEquals(Outcome.Executed(SmsCommand.UNLOCK, null), processor.process(parent, "NOVRIN UNLOCK ${code(1)}"))

        assertEquals(Outcome.RejectedCode, processor.process(parent, "NOVRIN UNLOCK ${code(1)}"))
        // A fresh Settings over the same storage is what the next SMS broadcast sees.
        val restarted = SmsCommandProcessor(Settings(store), actions)
        assertEquals(Outcome.RejectedCode, restarted.process(parent, "NOVRIN LOCK ${code(1)}"))
        assertEquals(listOf("unlock"), actions.calls)
    }

    @Test
    fun `older codes are rejected once a later one is used`() {
        assertTrue(processor.process(parent, "NOVRIN LOCK ${code(5)}") is Outcome.Executed)
        assertEquals(5L, settings.hotpLastUsed)
        assertEquals(Outcome.RejectedCode, processor.process(parent, "NOVRIN UNLOCK ${code(3)}"))
        assertEquals(1, settings.rejectedSmsCodes)
    }

    @Test
    fun `codes beyond the look-ahead window are rejected`() {
        assertEquals(Outcome.RejectedCode, processor.process(parent, "NOVRIN LOCK ${code(21)}"))
        assertEquals(0L, settings.hotpLastUsed)
        assertEquals(Outcome.Executed(SmsCommand.LOCK, null), processor.process(parent, "NOVRIN LOCK ${code(20)}"))
    }

    @Test
    fun `no secret enrolled means every code is rejected`() {
        settings.hotpSecret = null
        assertEquals(Outcome.RejectedCode, processor.process(parent, "NOVRIN LOCK ${code(1)}"))
        assertEquals(emptyList<String>(), actions.calls)
    }

    @Test
    fun `ordinary parent SMS is not a command and changes nothing`() {
        assertEquals(Outcome.IgnoredNotCommand(ParseStatus.NOT_NOVRIN), processor.process(parent, "Dinner is ready"))
        assertEquals(0L, settings.hotpLastUsed)
        assertEquals(0, settings.rejectedSmsCodes)
    }

    @Test
    fun `BEDTIME and BONUS act and STATUS is no longer recorded as pending (it replies now)`() {
        processor.process(parent, "NOVRIN BEDTIME ${code(1)}")
        processor.process(parent, "NOVRIN BONUS 30 ${code(2)}")
        processor.process(parent, "NOVRIN DATA OFF ${code(3)}")
        processor.process(parent, "NOVRIN STATUS ${code(4)}")
        assertEquals(listOf("bedtime", "bonus 30"), actions.calls)
        assertEquals(emptyList<String>(), settings.pendingCommands)
        assertEquals(4L, settings.hotpLastUsed)
    }

    @Test
    fun `DATA OFF with a valid code switches data off, ON switches it back, +N adds today's bonus`() {
        assertEquals(Outcome.Executed(SmsCommand.DATA, "OFF"), processor.process(parent, "NOVRIN DATA OFF ${code(1)}"))
        assertTrue(settings.dataOff, "DATA OFF sets dataOff")
        processor.process(parent, "NOVRIN DATA ON ${code(2)}")
        assertFalse(settings.dataOff, "DATA ON clears dataOff")
        processor.process(parent, "NOVRIN DATA +50 ${code(3)}")
        processor.process(parent, "NOVRIN DATA +25 ${code(4)}")
        // now() is 1,000 ms after the epoch: 1970-01-01 in Lagos.
        assertEquals(75L, settings.dataBonusMb(LocalDate.parse("1970-01-01")))
        assertEquals(emptyList<String>(), settings.pendingCommands)
    }

    @Test
    fun `DATA OFF with a wrong or reused code changes nothing`() {
        processor.process(parent, "NOVRIN DATA ON ${code(1)}")
        assertEquals(Outcome.RejectedCode, processor.process(parent, "NOVRIN DATA OFF ${code(1)}"))
        assertEquals(Outcome.RejectedCode, processor.process(parent, "NOVRIN DATA OFF 000000"))
        assertFalse(settings.dataOff)
    }
}
