package org.novrin.parent.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.parent.data.ChildNameRow
import org.novrin.parent.data.ControlsSource
import org.novrin.parent.domain.DeviceControls
import org.novrin.parent.domain.ScheduleRules
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private class FakeControls : ControlsSource {
    var stored = Json.parseToJsonElement("""{"camera":false,"apps":{"com.a.b":"off"},"future_key":7}""") as JsonObject
    val upserts = mutableListOf<Triple<String, String, JsonObject>>()
    val issued = mutableListOf<Pair<String, String>>()
    override fun children() = listOf(ChildNameRow("ada", "Ada"), ChildNameRow("tobi", "Tobi"))
    override fun deviceControls(childId: String) = stored
    override fun apps(childId: String) = listOf(ScheduleRules.Reported("com.a.b", "AB", false), ScheduleRules.Reported("com.android.settings", "Settings", true))
    override fun upsert(childId: String, column: String, value: JsonObject) { upserts += Triple(childId, column, value) }
    override fun issueToActiveDevices(childId: String, kind: String) = true.also { issued += childId to kind }
}

class ControlsStateTest {
    private fun holder(fake: FakeControls, scope: kotlinx.coroutines.CoroutineScope) =
        ControlsScreenState(fake, scope, onSignedOut = {}, initialChildId = "tobi", io = Dispatchers.Unconfined)

    @Test fun `a save re-reads, writes only device_controls with the other keys kept, and issues apply_rules`() = runBlocking {
        val fake = FakeControls()
        val h = holder(fake, this)
        h.load()
        assertEquals(false, h.state.value.controls.camera)
        // Changed on the server since the screen loaded: the save builds on what is stored now.
        fake.stored = Json.parseToJsonElement("""{"camera":false,"apps":{"com.a.b":"banned"},"future_key":8}""") as JsonObject
        h.setFlag("safe_browsing", true).job!!.join()
        val (child, column, value) = fake.upserts.single()
        assertEquals("tobi", child)
        assertEquals("device_controls", column)
        assertEquals(Json.parseToJsonElement("""{"camera":false,"apps":{"com.a.b":"banned"},"future_key":8,"safe_browsing":true}"""), value)
        assertEquals(listOf("tobi" to "apply_rules"), fake.issued)
        assertEquals(ScheduleLabels.SAVED, h.state.value.message)
        assertEquals(true, h.state.value.controls.safeBrowsing)
    }

    @Test fun `an app's state and protection save apps and protected_apps together`() = runBlocking {
        val fake = FakeControls()
        val h = holder(fake, this)
        h.load()
        h.setApp("com.c.d", "banned", protect = true).job!!.join()
        val value = fake.upserts.single().third
        assertEquals(Json.parseToJsonElement("""{"com.a.b":"off","com.c.d":"banned"}"""), value["apps"])
        assertEquals(Json.parseToJsonElement("""["com.c.d"]"""), value["protected_apps"])
    }

    @Test fun `a protected part of Android can't be turned off or banned, but can be left on`() = runBlocking {
        val fake = FakeControls()
        val h = holder(fake, this)
        h.load()
        assertEquals(DeviceControls.SYSTEM_ERROR, h.setApp("com.android.settings", "off", protect = false).errors["package"])
        assertEquals(DeviceControls.SYSTEM_ERROR, h.ban("com.google.android.gms").errors["package"])
        assertEquals(DeviceControls.NOVRIN_ERROR, h.ban("org.novrin.kids").errors["package"])
        assertTrue(fake.upserts.isEmpty() && fake.issued.isEmpty())
        h.ban("com.android.chrome").job!!.join()
        h.setApp("com.android.settings", "on", protect = true).job!!.join()
        assertEquals(2, fake.upserts.size)
    }

    @Test fun `stored controls are read tolerantly and app rows merge reported and listed apps`() {
        val c = DeviceControls.parse(Json.parseToJsonElement("""{"installs":"bogus","camera":"no","apps":{"org.novrin.kids":"off","x":"off","com.z.z":"banned"},"protected_apps":["com.p.p","com.p.p",5]}"""))
        assertEquals(DeviceControls.Controls(apps = mapOf("com.z.z" to "banned"), protectedApps = listOf("com.p.p")), c)
        val rows = DeviceControls.appRows(listOf(ScheduleRules.Reported("com.android.settings", "Settings", true)), c)
        assertEquals(listOf("com.p.p", "com.z.z", "Settings"), rows.map { it.name })
        assertEquals(listOf("on", "banned", "fun"), rows.map { it.pickerRow().category })
    }

    @Test fun `a quick switch of child ends on the child chosen last, not on a slower earlier load`() = runBlocking {
        val fake = FakeControls()
        val slow = CountDownLatch(1)
        val source = object : ControlsSource by fake {
            override fun deviceControls(childId: String) = fake.deviceControls(childId).also { if (childId == "ada") slow.await(5, TimeUnit.SECONDS) }
        }
        val h = ControlsScreenState(source, this, onSignedOut = {}, initialChildId = "tobi", io = Dispatchers.IO)
        h.load()
        val first = h.selectChild("ada")!!
        yield() // its load starts and waits on the slow read
        h.selectChild("tobi")!!.join()
        slow.countDown()
        first.join()
        assertEquals("tobi", h.state.value.childId)
        assertEquals(false, h.state.value.loading)
    }
}
