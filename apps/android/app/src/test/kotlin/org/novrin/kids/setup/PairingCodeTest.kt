package org.novrin.kids.setup

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.kids.setup.adb.PairResult
import org.novrin.kids.testing.MemoryStore

class PairingCodeTest {
    private val shell = FakeShell()
    private val checklist = SetupChecklist(shell, StoreSetupNotes(MemoryStore()), FakeDevice())
    private val pairCalls = mutableListOf<String>()
    private val pair: suspend (String) -> Checklist = { code -> pairCalls += code; checklist.pair(code) }

    @Test
    fun `six numbers are a pairing code`() {
        assertEquals("123456", validPairingCode("123456"))
        assertEquals("000000", validPairingCode("000000"))
    }

    @Test
    fun `anything else is not`() {
        for (bad in listOf("12345", "1234567", "12345a", "abcdef", "123 456", " 123456", "123456 ", "123456\n", "", "１２３４５６")) {
            assertNull(validPairingCode(bad), "accepted \"$bad\"")
        }
        assertNull(validPairingCode(null))
    }

    @Test
    fun `a rejected code never reaches pairing`() = runBlocking {
        for (bad in listOf("12345", "1234567", "12a456", "123 456", null)) {
            val reply = replyToPairingCode(bad, pair)
            assertEquals(PairReply(NOT_A_PAIRING_CODE, paired = false), reply)
        }
        assertTrue(pairCalls.isEmpty())
        assertFalse(shell.calls.any { it.startsWith("pair") })
    }

    @Test
    fun `a good code pairs and says go back`() = runBlocking {
        val reply = replyToPairingCode("123456", pair)
        assertEquals(PairReply(PAIRED_IN_NOTIFICATION, paired = true), reply)
        assertEquals(listOf("123456"), pairCalls)
        assertTrue("pair 123456" in shell.calls)
    }

    @Test
    fun `a failed pairing keeps the box and shows why`() = runBlocking {
        shell.pairResult = PairResult.WrongCode
        assertEquals(PairReply(pairMessage(PairResult.WrongCode), paired = false), replyToPairingCode("654321", pair))
        shell.pairResult = PairResult.NotFound
        assertEquals(PairReply(pairMessage(PairResult.NotFound), paired = false), replyToPairingCode("654321", pair))
    }
}
