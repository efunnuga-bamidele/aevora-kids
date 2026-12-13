package org.novrin.kids.setup

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.kids.setup.adb.PairResult
import org.novrin.kids.testing.MemoryStore

/** The notification shade: what was shown, in order, and whether the notice was removed. */
private class FakeShade : PairingNoticeShade {
    val shown = mutableListOf<PairingNotice>()
    var removed = 0
    val last get() = shown.last()
    override fun show(notice: PairingNotice) { shown += notice }
    override fun remove() { removed++ }
}

class PairingCodeBoxTest {
    private val device = FakeDevice()
    private val shell = FakeShell()
    private val checklist = SetupChecklist(shell, StoreSetupNotes(MemoryStore()), device)
    private val shade = FakeShade()
    private val pairCalls = mutableListOf<String>()
    private val pair: suspend (String) -> Checklist = { code -> pairCalls += code; checklist.pair(code) }

    private fun pairings() = shell.calls.filter { it.startsWith("pair") }

    @Test
    fun `a good code is checked, paired, and the notice says go back to Novrin`() = runBlocking {
        val box = PairingCodeBox(shade, pair)
        box.offer()
        assertEquals(PairingNotice(TYPE_THE_CODE, codeBox = true), shade.last)

        assertTrue(box.receive("123456"))
        assertEquals(PairingNotice(CHECKING_THE_CODE, codeBox = false), shade.last)
        assertTrue(pairCalls.isEmpty(), "the broadcast only checks the code; pairing runs in the job")

        box.pairWaiting()
        assertEquals(listOf("123456"), pairCalls)
        assertEquals(listOf("pair 123456"), pairings())
        assertEquals(PairingNotice(PAIRED_IN_NOTIFICATION, codeBox = false, opensNovrin = true), shade.last)

        box.dismissIfPaired()
        assertEquals(1, shade.removed)
    }

    @Test
    fun `a failed pairing keeps the box and shows why`() = runBlocking {
        shell.pairResult = PairResult.WrongCode
        val box = PairingCodeBox(shade, pair)
        box.receive("654321")
        box.pairWaiting()
        assertEquals(PairingNotice(pairMessage(PairResult.WrongCode), codeBox = true), shade.last)
        box.dismissIfPaired()
        assertEquals(0, shade.removed)
    }

    @Test
    fun `anything but 6 numbers is turned away and never reaches pairing`() = runBlocking {
        val box = PairingCodeBox(shade, pair)
        for (bad in listOf("12345", "1234567", "12a456", "123 456", " 123456", "", null)) {
            assertFalse(box.receive(bad), "accepted \"$bad\"")
            assertEquals(PairingNotice(NOT_A_PAIRING_CODE, codeBox = true), shade.last)
        }
        // Nothing is waiting: the job (if it ran) only offers the box again.
        box.pairWaiting()
        assertEquals(PairingNotice(TYPE_THE_CODE, codeBox = true), shade.last)
        assertTrue(pairCalls.isEmpty())
        assertTrue(pairings().isEmpty())
    }

    @Test
    fun `no pairing once Novrin is Device Owner`() = runBlocking {
        device.owner = true
        val box = PairingCodeBox(shade, pair)
        assertTrue(box.receive("123456"))
        box.pairWaiting()
        assertTrue(pairings().isEmpty())
        assertEquals("Novrin already looks after this phone. No pairing needed.", shade.last.text)
        assertFalse(shade.last.opensNovrin)
    }

    @Test
    fun `Android 17 without the local network permission, the notification says how to allow it and nothing is paired`() = runBlocking {
        device.sdkInt = LOCAL_NETWORK_PERMISSION_SDK
        device.localNetwork = false
        val box = PairingCodeBox(shade, pair)
        assertTrue(box.receive("123456"))
        box.pairWaiting()
        assertTrue(pairings().isEmpty())
        assertTrue(shell.calls.isEmpty(), "discovery was attempted: ${shell.calls}")
        // The box stays, so the code can be typed again once the permission is allowed.
        assertEquals(PairingNotice(ALLOW_LOCAL_NETWORK, codeBox = true), shade.last)
    }

    @Test
    fun `the box outlives the screen that offered it`() = runBlocking {
        // A screen offers the box and goes away; the phone then kills Novrin while Settings is in front. The reply
        // starts a new process, whose box was never offered by any screen: the code is still paired and answered.
        PairingCodeBox(shade, pair).offer()
        val afterRestart = PairingCodeBox(shade, pair)
        assertTrue(afterRestart.receive("123456"))
        afterRestart.pairWaiting()
        assertEquals(listOf("pair 123456"), pairings())
        assertEquals(PairingNotice(PAIRED_IN_NOTIFICATION, codeBox = false, opensNovrin = true), shade.last)
        assertEquals(0, shade.removed)
    }

    @Test
    fun `removed while pairing, the result is not shown again`() = runBlocking {
        lateinit var box: PairingCodeBox
        box = PairingCodeBox(shade) { code -> box.remove(); checklist.pair(code) }
        box.receive("123456")
        box.pairWaiting()
        assertEquals(1, shade.removed)
        assertEquals(PairingNotice(CHECKING_THE_CODE, codeBox = false), shade.last)
    }
}
