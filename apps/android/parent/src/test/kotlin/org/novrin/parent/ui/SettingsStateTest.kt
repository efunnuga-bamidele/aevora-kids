package org.novrin.parent.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.parent.auth.SignIn
import org.novrin.parent.data.Decision
import org.novrin.parent.data.ParentNumber
import org.novrin.parent.data.SettingsSource
import org.novrin.parent.data.SignedOutException
import org.novrin.parent.domain.ParentNumbers
import java.io.IOException

private class FakeSettings : SettingsSource {
    var list = listOf(ParentNumber("n1", "+2348031234567", true))
    var failure: Exception? = null
    var decision = Decision("Saved.", false)
    var numbersCalls = 0
    val calls = mutableListOf<String>()
    override fun numbers(): List<ParentNumber> {
        numbersCalls++
        failure?.let { throw it }
        return list
    }
    override fun add(raw: String, canSendSmsCommands: Boolean): Decision {
        calls += "add:$raw:$canSendSmsCommands"
        failure?.let { throw it }
        return decision
    }
    override fun setSmsCommands(id: String, can: Boolean): Decision {
        calls += "sms:$id:$can"
        failure?.let { throw it }
        return decision
    }
    override fun remove(id: String): Decision {
        calls += "remove:$id"
        failure?.let { throw it }
        return decision
    }
}

class SettingsStateTest {
    private var signedOut = 0

    private fun holder(fake: FakeSettings, scope: CoroutineScope) =
        SettingsState(fake, scope, onSignedOut = { signedOut++ }, io = Dispatchers.Unconfined)

    @Test fun `refresh loads the parent numbers`() = runBlocking {
        val fake = FakeSettings()
        val h = holder(fake, this)
        h.refresh()!!.join()
        assertEquals(fake.list, h.state.value.numbers)
        assertFalse(h.state.value.loading)
        assertNull(h.state.value.error)
    }

    @Test fun `a second refresh while loading does nothing`() = runBlocking {
        val h = holder(FakeSettings(), this)
        val first = h.refresh()!!
        assertNull(h.refresh())
        first.join()
    }

    @Test fun `refresh offline shows the offline message and keeps no numbers`() = runBlocking {
        val fake = FakeSettings().apply { failure = IOException("down") }
        val h = holder(fake, this)
        h.refresh()!!.join()
        assertEquals(SignIn.OFFLINE, h.state.value.error)
        assertNull(h.state.value.numbers)
        assertFalse(h.state.value.loading)
    }

    @Test fun `refresh with another failure shows the generic message`() = runBlocking {
        val fake = FakeSettings().apply { failure = IllegalStateException("boom") }
        val h = holder(fake, this)
        h.refresh()!!.join()
        assertEquals("Something went wrong loading your settings. Pull down to try again.", h.state.value.error)
    }

    @Test fun `refresh signed out calls onSignedOut and shows no error`() = runBlocking {
        val fake = FakeSettings().apply { failure = SignedOutException() }
        val h = holder(fake, this)
        h.refresh()!!.join()
        assertEquals(1, signedOut)
        assertNull(h.state.value.error)
    }

    @Test fun `a good add counts it, shows the notice and reloads the numbers`() = runBlocking {
        val fake = FakeSettings().apply { decision = Decision("Added.", false) }
        val h = holder(fake, this)
        h.add("0803 123 4567", true)!!.join()
        yield(); yield()
        assertEquals(listOf("add:0803 123 4567:true"), fake.calls)
        val s = h.state.value
        assertEquals(1, s.added)
        assertEquals("Added.", s.notice)
        assertFalse(s.noticeIsError)
        assertNull(s.phoneError)
        assertFalse(s.busy)
        assertEquals(1, fake.numbersCalls)
        assertEquals(fake.list, s.numbers)
    }

    @Test fun `a refused add shows under the field and does not reload`() = runBlocking {
        val fake = FakeSettings().apply { decision = Decision(ParentNumbers.PHONE_ERROR, true) }
        val h = holder(fake, this)
        h.add("12", false)!!.join()
        yield(); yield()
        val s = h.state.value
        assertEquals(ParentNumbers.PHONE_ERROR, s.phoneError)
        assertEquals(0, s.added)
        assertNull(s.notice)
        assertFalse(s.busy)
        assertEquals(0, fake.numbersCalls)
    }

    @Test fun `an add that cannot reach the internet shows a notice error`() = runBlocking {
        val fake = FakeSettings().apply { failure = IOException("down") }
        val h = holder(fake, this)
        h.add("0803 123 4567", false)!!.join()
        val s = h.state.value
        assertEquals(SignIn.OFFLINE, s.notice)
        assertTrue(s.noticeIsError)
        assertFalse(s.busy)
        assertEquals(0, s.added)
    }

    @Test fun `an add that fails otherwise shows the generic error`() = runBlocking {
        val fake = FakeSettings().apply { failure = IllegalStateException("boom") }
        val h = holder(fake, this)
        h.add("0803 123 4567", false)!!.join()
        assertEquals(ParentNumbers.ERROR, h.state.value.notice)
        assertTrue(h.state.value.noticeIsError)
    }

    @Test fun `a change while another is saving is ignored`() = runBlocking {
        val fake = FakeSettings()
        val h = holder(fake, this)
        val first = h.remove("n1")!!
        assertTrue(h.state.value.busy)
        assertNull(h.remove("n2"))
        assertNull(h.add("0803 123 4567", false))
        assertNull(h.setSmsCommands("n1", false))
        first.join()
        yield(); yield()
        assertEquals(listOf("remove:n1"), fake.calls)
    }

    @Test fun `setSmsCommands success shows the notice and reloads`() = runBlocking {
        val fake = FakeSettings().apply { decision = Decision(ParentNumbers.SAVED_OFFLINE, false) }
        val h = holder(fake, this)
        h.setSmsCommands("n1", false)!!.join()
        yield(); yield()
        assertEquals(listOf("sms:n1:false"), fake.calls)
        assertEquals(ParentNumbers.SAVED_OFFLINE, h.state.value.notice)
        assertFalse(h.state.value.noticeIsError)
        assertEquals(1, fake.numbersCalls)
    }

    @Test fun `setSmsCommands refusal is a notice error, not a field error, and does not reload`() = runBlocking {
        val fake = FakeSettings().apply { decision = Decision("Could not save.", true) }
        val h = holder(fake, this)
        h.setSmsCommands("n1", true)!!.join()
        yield(); yield()
        val s = h.state.value
        assertEquals("Could not save.", s.notice)
        assertTrue(s.noticeIsError)
        assertNull(s.phoneError)
        assertEquals(0, fake.numbersCalls)
    }

    @Test fun `setSmsCommands offline shows the offline notice`() = runBlocking {
        val fake = FakeSettings().apply { failure = IOException("down") }
        val h = holder(fake, this)
        h.setSmsCommands("n1", true)!!.join()
        assertEquals(SignIn.OFFLINE, h.state.value.notice)
        assertTrue(h.state.value.noticeIsError)
        assertFalse(h.state.value.busy)
    }

    @Test fun `remove success shows the notice and reloads`() = runBlocking {
        val fake = FakeSettings().apply { decision = Decision(ParentNumbers.REMOVED_OFFLINE, false) }
        val h = holder(fake, this)
        h.remove("n1")!!.join()
        yield(); yield()
        assertEquals(listOf("remove:n1"), fake.calls)
        assertEquals(ParentNumbers.REMOVED_OFFLINE, h.state.value.notice)
        assertFalse(h.state.value.noticeIsError)
        assertEquals(1, fake.numbersCalls)
    }

    @Test fun `remove refusal shows an error notice`() = runBlocking {
        val fake = FakeSettings().apply { decision = Decision("Could not remove.", true) }
        val h = holder(fake, this)
        h.remove("n1")!!.join()
        assertEquals("Could not remove.", h.state.value.notice)
        assertTrue(h.state.value.noticeIsError)
    }

    @Test fun `a change signed out calls onSignedOut`() = runBlocking {
        val fake = FakeSettings().apply { failure = SignedOutException() }
        val h = holder(fake, this)
        h.remove("n1")!!.join()
        assertEquals(1, signedOut)
    }

    @Test fun `a new change clears the previous notice and field error`() = runBlocking {
        val fake = FakeSettings().apply { decision = Decision(ParentNumbers.PHONE_ERROR, true) }
        val h = holder(fake, this)
        h.add("12", false)!!.join()
        assertNotNull(h.state.value.phoneError)
        val next = h.remove("n1")!!
        assertNull(h.state.value.phoneError)
        assertNull(h.state.value.notice)
        next.join()
    }

    @Test fun `reset returns to the empty state`() = runBlocking {
        val h = holder(FakeSettings(), this)
        h.refresh()!!.join()
        h.reset()
        assertEquals(SettingsState.State(), h.state.value)
    }
}
