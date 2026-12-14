package org.novrin.parent.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.parent.data.DeviceDetail
import org.novrin.parent.data.Outcome

class DeviceStateTest {
    private fun detail(vararg statuses: String) = DeviceDetail(
        device("d1", "tobi"), "Tobi", statuses.map { command(it) }, released = false, location = null, fetchedAtMs = 0, fromCache = false,
    )

    @Test fun `lock and remove Novrin are not sent until the parent says yes`() = runBlocking {
        val fake = FakeDevices().apply { detail = detail() }
        val holder = DeviceScreenState("d1", fake, this, onSignedOut = {}, io = Dispatchers.Unconfined)

        for (action in listOf(DeviceActions.lock("Tobi's android phone"), DeviceActions.release)) {
            holder.request(action)?.join()
            assertTrue(fake.sent.isEmpty(), "${action.kind} was sent before the parent confirmed")
            assertEquals(action, holder.state.value.confirming)
        }
        holder.cancel()
        assertNull(holder.state.value.confirming)
        assertNull(holder.confirm(), "nothing to confirm after Cancel")
        assertTrue(fake.sent.isEmpty())

        holder.request(DeviceActions.lock("Tobi's android phone"))
        holder.confirm()!!.join()
        assertEquals(listOf("lock" to emptyMap<String, String>()), fake.sent)
        assertEquals("Sent. The device will act on it when it next connects.", holder.state.value.message)
    }

    @Test fun `controls without a question are sent at once, and a refusal is shown in the website's words`() = runBlocking {
        val fake = FakeDevices().apply { detail = detail(); sendOutcome = Outcome.Failed("Bonus time must be 1 to 240 minutes.") }
        val holder = DeviceScreenState("d1", fake, this, onSignedOut = {}, io = Dispatchers.Unconfined)
        holder.request(DeviceActions.bonus("500"))!!.join()
        assertEquals(listOf("bonus" to mapOf("minutes" to "500")), fake.sent)
        assertEquals("Bonus time must be 1 to 240 minutes.", holder.state.value.message)
        holder.messageShown()
        assertNull(holder.state.value.message)
    }

    @Test fun `remove Novrin, once confirmed, says what happens next`() = runBlocking {
        val fake = FakeDevices().apply { detail = detail() }
        val holder = DeviceScreenState("d1", fake, this, onSignedOut = {}, io = Dispatchers.Unconfined)
        holder.request(DeviceActions.release)
        holder.confirm()!!.join()
        assertEquals("release", fake.sent.single().first)
        assertTrue(holder.state.value.message!!.startsWith("Sent. When the phone next connects it lifts all limits"))
    }

    @Test fun `auto refresh runs every 4 s while a command waits and every 30 s otherwise`() = runBlocking {
        val fake = FakeDevices().apply { detail = detail("done", "failed") }
        val holder = DeviceScreenState("d1", fake, this, onSignedOut = {}, io = Dispatchers.Unconfined)
        holder.load()
        assertEquals(30_000, holder.refreshDelayMs())

        fake.detail = detail("queued", "done")
        holder.load()
        assertEquals(4_000, holder.refreshDelayMs())

        fake.detail = detail("delivered")
        holder.load()
        assertEquals(4_000, holder.refreshDelayMs())

        fake.detail = detail("done")
        holder.load()
        assertEquals(30_000, holder.refreshDelayMs())
    }

    @Test fun `sending a command re-reads the page, so the faster refresh starts at once`() = runBlocking {
        val fake = FakeDevices().apply { detail = detail("done") }
        val holder = DeviceScreenState("d1", fake, this, onSignedOut = {}, io = Dispatchers.Unconfined)
        holder.load()
        assertEquals(30_000, holder.refreshDelayMs())
        fake.detail = detail("queued", "done")
        holder.request(DeviceActions.unlock)!!.join()
        assertEquals(4_000, holder.refreshDelayMs())
    }

    @Test fun `a device that is gone says so`() = runBlocking {
        val fake = FakeDevices()
        val holder = DeviceScreenState("d1", fake, this, onSignedOut = {}, io = Dispatchers.Unconfined)
        holder.load()
        assertTrue(holder.state.value.gone)
    }
}
