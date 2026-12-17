package org.novrin.parent.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.parent.data.ChildNameRow
import org.novrin.parent.data.CodeOutcome
import org.novrin.parent.data.CommandRow
import org.novrin.parent.data.DeviceDetail
import org.novrin.parent.data.DeviceList
import org.novrin.parent.data.DeviceRow
import org.novrin.parent.data.DevicesSource
import org.novrin.parent.data.EnrolCode
import org.novrin.parent.data.Outcome
import org.novrin.parent.domain.Devices.Tone
import java.time.Instant

private val NOW = Instant.parse("2026-12-13T12:00:00Z").toEpochMilli()
private fun hoursAgo(h: Double) = Instant.ofEpochMilli(NOW - (h * 3_600_000).toLong()).toString()

/** A DevicesSource that records what the screens ask of it. */
internal class FakeDevices : DevicesSource {
    var list = DeviceList(emptyList(), emptyList(), emptySet(), NOW, fromCache = false)
    var detail: DeviceDetail? = null
    var sendOutcome: Outcome = Outcome.Done("Sent. The device will act on it when it next connects.")
    val sent = mutableListOf<Pair<String, Map<String, String>>>()
    val added = mutableListOf<Pair<ChildNameRow, String>>()
    var detailReads = 0

    override fun list() = list
    override fun detail(id: String) = detail.also { detailReads++ }
    override fun sendCommand(deviceId: String, kind: String, input: Map<String, String>): Outcome {
        sent += kind to input
        return sendOutcome
    }
    override fun addDevice(child: ChildNameRow, platform: String): CodeOutcome {
        added += child to platform
        return CodeOutcome.Ok(EnrolCode("new-device", platform, child.name, "12345678", "2026-12-13T12:30:00Z"))
    }
    var renewed: CodeOutcome = CodeOutcome.Ok(EnrolCode("d1", "android", "Tobi", "87654321", "2026-12-13T13:00:00Z"))
    var ownerOutcome: Outcome = Outcome.Done()
    var smsOutcome: Outcome = Outcome.Done("NOVRIN LOCK 123456")
    var totp: ByteArray? = null
    /** Each device-page write, as "renew", "delete-pending", "status:lost", "remove", "sms:BONUS:30". */
    val writes = mutableListOf<String>()
    override fun renewCode(device: DeviceRow, childName: String?) = renewed.also { writes += "renew" }
    override fun deletePending(device: DeviceRow) = ownerOutcome.also { writes += "delete-pending" }
    override fun setOwnerStatus(deviceId: String, status: String) = ownerOutcome.also { writes += "status:$status" }
    override fun removeDevice(deviceId: String) = ownerOutcome.also { writes += "remove" }
    override fun smsText(deviceId: String, choice: String, amount: String) = smsOutcome.also { writes += "sms:$choice:$amount" }
    override fun totpSecret(deviceId: String) = totp.also { writes += "totp" }
}

internal fun device(id: String, child: String, status: String = "active", seen: String? = hoursAgo(0.1), battery: Int? = null, protected: Boolean? = null, model: String? = null, platform: String = "android") =
    DeviceRow(id, child, platform, model, status, seen, battery, protected)

internal fun command(status: String) = CommandRow("c-$status", "lock", null, status, "2026-12-13T11:59:00Z")

class DevicesStateTest {
    private val ada = ChildNameRow("ada", "Ada")
    private val tobi = ChildNameRow("tobi", "Tobi")

    @Test fun `groups devices under each child, in the family's order, with the website's status words`() {
        val list = DeviceList(
            children = listOf(ada, tobi, ChildNameRow("kemi", "Kemi")),
            devices = listOf(
                device("t1", "tobi", battery = 80, model = "Pixel 7", protected = true),
                device("a1", "ada", status = "pending", seen = null),
                device("t2", "tobi", seen = hoursAgo(30.0), protected = false),
                device("a2", "ada", status = "lost"),
                device("t3", "tobi"),
                device("x1", "someone-else"),
            ),
            released = setOf("t3"),
            fetchedAtMs = NOW, fromCache = true,
        )
        val groups = groupDevices(list, NOW)
        assertEquals(listOf("Ada", "Tobi", "Kemi"), groups.map { it.name })
        assertEquals(listOf("a1", "a2"), groups[0].devices.map { it.id })
        assertEquals(listOf("t1", "t2", "t3"), groups[1].devices.map { it.id })
        assertTrue(groups[2].devices.isEmpty())

        val pending = groups[0].devices[0]
        assertEquals("Waiting to be set up", pending.detail)
        assertTrue(pending.pending)
        assertFalse(groups[0].devices[1].pending)
        assertEquals(Tone.WARN, pending.health.tone)
        assertEquals("Lost", groups[0].devices[1].health.label)

        val (online, stale, released) = groups[1].devices
        assertEquals("Android phone · Pixel 7", online.title)
        assertEquals("Active", online.health.label)
        assertEquals("Last seen 6 min ago · battery 80%", online.detail)
        assertNull(online.warning, "a protected phone needs no warning")
        assertEquals("Not seen recently", stale.health.label)
        assertTrue(stale.warning!!.startsWith("Not protected"))
        assertEquals("Removed", released.health.label)
    }

    @Test fun `add a device calls the repository with the chosen child and platform, and hands back the new id`() = runBlocking {
        val fake = FakeDevices().apply { list = list.copy(children = listOf(ada, tobi)) }
        val opened = mutableListOf<String>()
        val holder = DevicesListState(fake, this, onSignedOut = {}, onCreated = { opened += it.deviceId }, io = Dispatchers.Unconfined)
        holder.refresh()!!.join()
        holder.openAdd()

        holder.addDevice("tobi", "windows")!!.join()

        assertEquals(listOf(tobi to "windows"), fake.added)
        assertEquals(listOf("new-device"), opened)
        assertFalse(holder.state.value.addOpen)
    }

    @Test fun `add a device from a child's page opens the dialog with that child chosen and adds for them`() = runBlocking {
        val fake = FakeDevices().apply { list = list.copy(children = listOf(ada, tobi)) }
        val opened = mutableListOf<String>()
        val holder = DevicesListState(fake, this, onSignedOut = {}, onCreated = { opened += it.deviceId }, io = Dispatchers.Unconfined)
        holder.refresh()!!.join()

        holder.openAdd("tobi")
        assertTrue(holder.state.value.addOpen)
        assertEquals("tobi", holder.state.value.addChildId)

        holder.addDevice(holder.state.value.addChildId, "android")!!.join()

        assertEquals(listOf(tobi to "android"), fake.added)
        assertEquals(listOf("new-device"), opened, "the set-up code is shown on the new device's page, as from the Devices tab")
        assertFalse(holder.state.value.addOpen)
        assertNull(holder.state.value.addChildId)
    }

    @Test fun `the Devices tab's own Add a device starts with no child chosen, and closing forgets the chosen child`() {
        val holder = DevicesListState(FakeDevices(), kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined), onSignedOut = {}, onCreated = {}, io = Dispatchers.Unconfined)
        holder.openAdd("ada")
        holder.closeAdd()
        assertNull(holder.state.value.addChildId)
        holder.openAdd()
        assertNull(holder.state.value.addChildId)
    }

    @Test fun `add a device without a child chosen asks for one and calls nothing`() = runBlocking {
        val fake = FakeDevices().apply { list = list.copy(children = listOf(ada, tobi)) }
        val holder = DevicesListState(fake, this, onSignedOut = {}, onCreated = {}, io = Dispatchers.Unconfined)
        holder.refresh()!!.join()
        assertNull(holder.addDevice(null, "android"))
        assertEquals("Choose a child.", holder.state.value.addError)
        assertTrue(fake.added.isEmpty())
    }
}

class InitialAddChildTest {
    @Test fun `a preselected child missing from the list chooses nobody, not the only other child`() =
        assertNull(initialAddChild("new", listOf("other")))
    @Test fun `a preselected child in the list is chosen`() = assertEquals("b", initialAddChild("b", listOf("a", "b")))
    @Test fun `with nothing preselected one child is chosen`() = assertEquals("a", initialAddChild(null, listOf("a")))
    @Test fun `with nothing preselected and two children nobody is chosen`() = assertNull(initialAddChild(null, listOf("a", "b")))
}
