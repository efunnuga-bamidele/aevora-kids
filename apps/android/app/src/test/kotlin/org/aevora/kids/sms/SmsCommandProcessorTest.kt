package org.aevora.kids.sms

import org.aevora.kids.rules.Codes
import org.aevora.kids.rules.ParseStatus
import org.aevora.kids.rules.SmsCommand
import org.aevora.kids.sms.SmsCommandProcessor.Outcome
import org.aevora.kids.store.Settings
import org.aevora.kids.testing.MemoryStore
import org.aevora.kids.testing.RecordingActions
import org.aevora.kids.testing.UnreadableStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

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
        assertEquals(Outcome.IgnoredNotParent, processor.process("+2348099999999", "AEVORA LOCK ${code(1)}"))
        assertEquals(emptyList<String>(), actions.calls)
        assertEquals(before, store.map, "nothing is stored for a stranger's SMS")
    }

    @Test
    fun `letter sender IDs never match, even if a bad parent number was entered`() {
        settings.parentNumbers = setOf("Mum", "-", "+", "08031234567")
        assertEquals(setOf(parent), settings.parentNumbers)
        for (sender in listOf("Mum", "MTN", "-", "+", "Bank2348031234567")) {
            assertEquals(Outcome.IgnoredNotParent, processor.process(sender, "AEVORA LOCK ${code(1)}"), sender)
        }
        assertEquals(emptyList<String>(), actions.calls)
        assertEquals(0L, settings.hotpLastUsed)
    }

    @Test
    fun `an unreadable store ignores every SMS without crashing`() {
        val unreadable = SmsCommandProcessor(Settings(UnreadableStore()), actions)
        assertEquals(Outcome.IgnoredStoreUnreadable, unreadable.process(parent, "AEVORA LOCK ${code(1)}"))
        assertEquals(emptyList<String>(), actions.calls)
    }

    @Test
    fun `parent number matches in any local format and LOCK acts`() {
        val out = processor.process("0803 123 4567", "aevora lock ${code(1)}")
        assertEquals(Outcome.Executed(SmsCommand.LOCK, null), out)
        assertEquals(listOf("lock"), actions.calls)
        assertEquals(1L, settings.hotpLastUsed)
    }

    @Test
    fun `a code cannot be reused, even after the app restarts`() {
        assertEquals(Outcome.Executed(SmsCommand.UNLOCK, null), processor.process(parent, "AEVORA UNLOCK ${code(1)}"))

        assertEquals(Outcome.RejectedCode, processor.process(parent, "AEVORA UNLOCK ${code(1)}"))
        // A fresh Settings over the same storage is what the next SMS broadcast sees.
        val restarted = SmsCommandProcessor(Settings(store), actions)
        assertEquals(Outcome.RejectedCode, restarted.process(parent, "AEVORA LOCK ${code(1)}"))
        assertEquals(listOf("unlock"), actions.calls)
    }

    @Test
    fun `older codes are rejected once a later one is used`() {
        assertTrue(processor.process(parent, "AEVORA LOCK ${code(5)}") is Outcome.Executed)
        assertEquals(5L, settings.hotpLastUsed)
        assertEquals(Outcome.RejectedCode, processor.process(parent, "AEVORA UNLOCK ${code(3)}"))
        assertEquals(1, settings.rejectedSmsCodes)
    }

    @Test
    fun `codes beyond the look-ahead window are rejected`() {
        assertEquals(Outcome.RejectedCode, processor.process(parent, "AEVORA LOCK ${code(21)}"))
        assertEquals(0L, settings.hotpLastUsed)
        assertEquals(Outcome.Executed(SmsCommand.LOCK, null), processor.process(parent, "AEVORA LOCK ${code(20)}"))
    }

    @Test
    fun `no secret enrolled means every code is rejected`() {
        settings.hotpSecret = null
        assertEquals(Outcome.RejectedCode, processor.process(parent, "AEVORA LOCK ${code(1)}"))
        assertEquals(emptyList<String>(), actions.calls)
    }

    @Test
    fun `ordinary parent SMS is not a command and changes nothing`() {
        assertEquals(Outcome.IgnoredNotCommand(ParseStatus.NOT_AEVORA), processor.process(parent, "Dinner is ready"))
        assertEquals(0L, settings.hotpLastUsed)
        assertEquals(0, settings.rejectedSmsCodes)
    }

    @Test
    fun `BEDTIME acts and BONUS DATA STATUS are recorded for later slices`() {
        processor.process(parent, "AEVORA BEDTIME ${code(1)}")
        processor.process(parent, "AEVORA BONUS 30 ${code(2)}")
        processor.process(parent, "AEVORA DATA OFF ${code(3)}")
        processor.process(parent, "AEVORA STATUS ${code(4)}")
        assertEquals(listOf("bedtime"), actions.calls)
        assertEquals(listOf("1000|BONUS|30", "1000|DATA|OFF", "1000|STATUS|"), settings.pendingCommands)
        assertEquals(4L, settings.hotpLastUsed)
    }
}
