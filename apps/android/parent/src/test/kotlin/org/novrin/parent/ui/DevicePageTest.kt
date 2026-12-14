package org.novrin.parent.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.kids.rules.Codes
import org.novrin.parent.data.CommandRow
import org.novrin.parent.data.DeviceDetail
import org.novrin.parent.data.EnrolCode
import org.novrin.parent.data.Outcome
import org.novrin.parent.domain.Devices.Tone
import java.time.Instant
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val AT = Instant.parse("2026-12-13T12:00:00Z").toEpochMilli()

class DevicePageTest {
    private fun page(status: String = "active", commands: List<CommandRow> = emptyList()) =
        DeviceDetail(device("d1", "tobi", status = status), "Tobi", commands, released = false, location = null, fetchedAtMs = 0, fromCache = false)

    private fun holder(fake: FakeDevices, scope: kotlinx.coroutines.CoroutineScope, code: EnrolCode? = null, left: () -> Unit = {}, now: () -> Long = { AT }, sleep: suspend (Long) -> Unit = {}) =
        DeviceScreenState("d1", fake, scope, onSignedOut = {}, initialCode = code, onLeft = left, io = Dispatchers.Unconfined, nowMs = now, sleep = sleep)

    @Test fun `command history is latest first, with the website's labels and times`() {
        val rows = listOf(
            CommandRow("a", "lock", null, "done", "2026-12-13T11:00:00Z"),
            CommandRow("b", "bonus", JsonObject(mapOf("minutes" to JsonPrimitive(30))), "queued", "2026-12-13T11:54:59.500+00:00"),
            CommandRow("c", "bedtime", JsonObject(mapOf("on" to JsonPrimitive(true))), "failed", "2026-12-13T11:30:00Z"),
            CommandRow("d", "status", null, "weird", "2026-12-10T12:00:00Z"),
        )
        val lines = commandHistory(rows, AT)
        assertEquals(listOf("b", "c", "a", "d"), lines.map { it.id })
        assertEquals(listOf("Bonus 30 min", "Bedtime on", "Lock", "Ask for status"), lines.map { it.label })
        assertEquals(listOf("5 min ago", "30 min ago", "1 h ago", "3 days ago"), lines.map { it.time })
        assertEquals(listOf("Waiting" to Tone.WARN, "Failed" to Tone.DANGER, "Done" to Tone.OK, "weird" to Tone.MUTED), lines.map { it.status.label to it.status.tone })
    }

    @Test fun `the set-up code counts down, and once expired says so and New code gets a fresh one`() = runBlocking {
        val code = EnrolCode("d1", "android", "Tobi", "12345678", "2026-12-13T12:30:00Z")
        assertEquals(SetupCodeUi("1234 5678", "Expires in 30:00. Use it once.", expired = false), setupCode(code, AT))
        assertEquals("Expires in 0:01. Use it once.", setupCode(code, AT + 30 * 60_000 - 1).line)
        val expired = setupCode(code, AT + 30 * 60_000)
        assertTrue(expired.expired)
        assertEquals("This code has expired. Get a new one.", expired.line)

        val fake = FakeDevices().apply { detail = page("pending") }
        val h = holder(fake, this, code)
        h.load()
        h.newCode()!!.join()
        assertEquals(listOf("renew"), fake.writes)
        assertEquals("87654321", h.state.value.code!!.code)
        assertFalse(setupCode(h.state.value.code!!, AT + 30 * 60_000).expired)
    }

    @Test fun `the code made by Add a device is shown on the new device's page at once`() = runBlocking {
        var created: EnrolCode? = null
        val fake = FakeDevices().apply { list = list.copy(children = listOf(org.novrin.parent.data.ChildNameRow("tobi", "Tobi"))) }
        val devices = DevicesListState(fake, this, onSignedOut = {}, onCreated = { created = it }, io = Dispatchers.Unconfined)
        devices.refresh()!!.join()
        devices.addDevice("tobi", "android")!!.join()
        val page = holder(fake, this, created)
        assertEquals("12345678", page.state.value.code?.code)
        assertEquals("1234 5678", setupCode(page.state.value.code!!, AT).code)
    }

    @Test fun `the offline code is worked out again at each 30-s boundary and forgotten on leaving`() = runBlocking {
        val secret = ByteArray(20) { it.toByte() }
        val fake = FakeDevices().apply { detail = page(); totp = secret }
        var clock = AT + 25_000  // 5 s before the window ends
        val waits = Channel<Long>()
        val resume = Channel<Unit>()
        val h = holder(fake, this, now = { clock }, sleep = { ms -> waits.send(ms); resume.receive(); clock += ms })

        val job = h.showOfflineCode()!!
        assertEquals(5_000, waits.receive())
        val first = h.state.value.offline!!
        assertEquals(Codes.totp(secret, (AT + 25_000) / 1000), first.code)
        assertEquals(AT + 30_000, first.untilMs)

        resume.send(Unit)
        assertEquals(30_000, waits.receive())
        val second = h.state.value.offline!!
        assertEquals(Codes.totp(secret, (AT + 30_000) / 1000), second.code)
        assertNotEquals(first.code, second.code)
        assertEquals(AT + 60_000, second.untilMs)

        h.leave()
        assertNull(h.state.value.offline, "the code is still shown after leaving the page")
        job.join()
        assertTrue(job.isCancelled, "the code keeps being worked out after leaving the page")
        assertEquals(1, fake.writes.count { it == "totp" }, "the secret is read once per showing")
    }

    @Test fun `Open SMS app gets smsto and the exact text`() = runBlocking {
        val fake = FakeDevices().apply { detail = page(); smsOutcome = Outcome.Done("NOVRIN BONUS 30 123456") }
        val h = holder(fake, this)
        h.makeSms("BONUS", "30")!!.join()
        assertEquals(listOf("sms:BONUS:30"), fake.writes)
        val text = h.state.value.sms!!
        assertEquals(SmsIntentData("smsto:", "NOVRIN BONUS 30 123456"), smsIntent(null, text))
        assertEquals(SmsIntentData("smsto:+2348012345678", "NOVRIN LOCK 1"), smsIntent("+234 801 234 5678", "NOVRIN LOCK 1"))

        fake.smsOutcome = Outcome.Failed("Bonus time must be 1 to 240 minutes.")
        h.makeSms("BONUS", "500")!!.join()
        assertNull(h.state.value.sms)
        assertEquals("Bonus time must be 1 to 240 minutes.", h.state.value.message)
    }

    @Test fun `lost, retire, remove and delete change nothing until the parent says yes`() = runBlocking {
        val fake = FakeDevices().apply { detail = page() }
        var left = 0
        val h = holder(fake, this, left = { left++ })
        h.load()
        for (action in OwnerAction.entries) {
            h.ask(action)
            assertEquals(action, h.state.value.asking)
            h.cancelAsk()
        }
        assertNull(h.confirmOwner())
        assertTrue(fake.writes.isEmpty())
        assertEquals("Retire this device? It will stop receiving commands. This cannot be undone here.", OwnerAction.RETIRE.confirm.text)

        h.ask(OwnerAction.LOST); h.confirmOwner()!!.join()
        h.ask(OwnerAction.RETIRE); h.confirmOwner()!!.join()
        assertEquals(listOf("status:lost", "status:retired"), fake.writes)
        assertEquals(0, left, "marking lost or retired stays on the page")

        h.ask(OwnerAction.REMOVE); h.confirmOwner()!!.join()
        assertEquals("remove", fake.writes.last())
        assertEquals(1, left, "after removing, the app goes back to Devices")

        fake.detail = page("pending"); h.load()
        h.ask(OwnerAction.DELETE_PENDING); h.confirmOwner()!!.join()
        assertEquals("delete-pending", fake.writes.last())
        assertEquals(2, left)

        fake.ownerOutcome = Outcome.Failed("Could not remove the device. It may already be gone.")
        h.ask(OwnerAction.REMOVE); h.confirmOwner()!!.join()
        assertEquals(2, left, "a refusal stays on the page")
        assertEquals("Could not remove the device. It may already be gone.", h.state.value.message)
    }
}
