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
import org.novrin.parent.data.ScheduleSource
import org.novrin.parent.domain.DeviceControls
import org.novrin.parent.domain.ScheduleRules
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private class FakeSchedule : ScheduleSource {
    var children = listOf(ChildNameRow("ada", "Ada"), ChildNameRow("tobi", "Tobi"))
    var stored = ScheduleRules.Stored(
        modes = Json.parseToJsonElement("""{"slots":[{"kind":"bedtime","days":[1,2],"from":"21:00","to":"06:00"}],"x":1}"""),
        dailyCaps = Json.parseToJsonElement("""{"fun_school_day":60,"other":5}"""),
    )
    var told = true
    val upserts = mutableListOf<Triple<String, String, JsonObject>>()
    val issued = mutableListOf<Pair<String, String>>()
    override fun children() = children
    override fun stored(childId: String) = stored
    override fun apps(childId: String) = listOf(ScheduleRules.Reported("com.a.b", "AB", false))
    override fun upsert(childId: String, column: String, value: JsonObject) { upserts += Triple(childId, column, value) }
    override fun issueToActiveDevices(childId: String, kind: String) = told.also { issued += childId to kind }
}

class ScheduleStateTest {
    private fun holder(fake: FakeSchedule, scope: kotlinx.coroutines.CoroutineScope, child: String? = null) =
        ScheduleScreenState(fake, scope, onSignedOut = {}, initialChildId = child, io = Dispatchers.Unconfined)

    @Test fun `loads the chosen child, or the first, and switches child`() = runBlocking {
        val fake = FakeSchedule()
        val h = holder(fake, this)
        h.load()
        assertEquals("ada", h.state.value.childId)
        assertEquals(1, h.state.value.slots.size)
        assertEquals(listOf("com.a.b"), h.state.value.apps.map { it.pkg })
        h.selectChild("tobi")!!.join()
        assertEquals("Tobi", h.state.value.childName)
    }

    @Test fun `a fun time save writes only daily_caps, keeps other keys, and tells the phones`() = runBlocking {
        val fake = FakeSchedule()
        val h = holder(fake, this, "tobi")
        h.load()
        h.setCaps("", "90").job!!.join()
        val (child, column, value) = fake.upserts.single()
        assertEquals("tobi", child)
        assertEquals("daily_caps", column)
        assertEquals(Json.parseToJsonElement("""{"other":5,"fun_weekend":90}"""), value, "an empty box removes only its key")
        assertEquals(listOf("tobi" to "apply_rules"), fake.issued)
        assertEquals(ScheduleLabels.SAVED, h.state.value.message)
        assertEquals(ScheduleRules.Caps(null, 90), h.state.value.caps)
    }

    @Test fun `editing a slot is one write of modes`() = runBlocking {
        val fake = FakeSchedule()
        val h = holder(fake, this)
        h.load()
        val old = h.state.value.slots.single()
        h.editSlot(old, "free", listOf(6, 7), "10:00", "12:00").job!!.join()
        val (_, column, value) = fake.upserts.single()
        assertEquals("modes", column)
        assertEquals(listOf(ScheduleRules.Slot("free", listOf(6, 7), "10:00", "12:00")), ScheduleRules.parseSlots(value))
        assertEquals(Json.parseToJsonElement("1"), value["x"])
        assertEquals(1, fake.issued.size)
    }

    @Test fun `editing the first of three slots keeps it first`() = runBlocking {
        val fake = FakeSchedule().apply {
            stored = ScheduleRules.Stored(modes = Json.parseToJsonElement(
                """{"slots":[{"kind":"bedtime","days":[1],"from":"21:00","to":"06:00"},{"kind":"school","days":[2],"from":"08:00","to":"14:00"},{"kind":"free","days":[3],"from":"16:00","to":"18:00"}]}""",
            ))
        }
        val h = holder(fake, this)
        h.load()
        val first = h.state.value.slots.first()
        h.editSlot(first, "bedtime", listOf(1), "22:00", "06:00").job!!.join()
        assertEquals(listOf("bedtime", "school", "free"), ScheduleRules.parseSlots(fake.upserts.single().third).map { it.kind })
        assertEquals("22:00", ScheduleRules.parseSlots(fake.upserts.single().third).first().from)
    }

    @Test fun `a category save writes app_categories only`() = runBlocking {
        val fake = FakeSchedule()
        val h = holder(fake, this)
        h.load()
        h.setCategory("com.a.b", "blocked").job!!.join()
        assertEquals(listOf("app_categories"), fake.upserts.map { it.second })
        assertEquals("blocked", h.state.value.categories["com.a.b"])
    }

    @Test fun `phones that could not be told show the failure message`() = runBlocking {
        val fake = FakeSchedule().apply { told = false }
        val h = holder(fake, this)
        h.load()
        h.deleteSlot(h.state.value.slots.single()).job!!.join()
        assertEquals(1, fake.upserts.size)
        assertEquals(ScheduleLabels.NOT_TOLD, h.state.value.message)
    }

    @Test fun `invalid input saves nothing and returns the website's errors`() = runBlocking {
        val fake = FakeSchedule()
        val h = holder(fake, this)
        h.load()
        assertEquals("The start and end times must be different.", h.addSlot("bedtime", listOf(1), "21:00", "21:00").errors["time"])
        assertEquals("Enter whole minutes from 0 to 720.", h.setCaps("721", "").errors["fun_school_day"])
        assertTrue(h.setCategory("org.novrin.kids", "blocked").errors.containsKey("package"))
        assertTrue(fake.upserts.isEmpty() && fake.issued.isEmpty())
    }

    @Test fun `a protected part of Android can't be Blocked, but can take another category`() = runBlocking {
        val fake = FakeSchedule()
        val h = holder(fake, this)
        h.load()
        assertEquals(DeviceControls.SYSTEM_ERROR, h.setCategory("com.google.android.gms", "blocked").errors["package"])
        assertEquals(DeviceControls.SYSTEM_ERROR, h.setCategory("android", "blocked").errors["package"])
        assertTrue(fake.upserts.isEmpty() && fake.issued.isEmpty())
        h.setCategory("com.google.android.gms", "always").job!!.join()
        assertEquals(listOf("app_categories"), fake.upserts.map { it.second })
    }
}

class AppPickerStateTest {
    private val rows = ScheduleRules.appRows(
        listOf(
            ScheduleRules.Reported("com.whatsapp", "WhatsApp", false),
            ScheduleRules.Reported("com.android.settings", "Settings", true),
            ScheduleRules.Reported("com.google.android.gms", "Play services", true),
        ),
        mapOf("com.google.android.gms" to "always", "com.zhiliaoapp.musically" to "blocked"),
    )

    @Test fun `system apps are hidden unless asked for or given a category, and search matches name or package`() {
        assertEquals(listOf("com.zhiliaoapp.musically", "Play services", "WhatsApp"), AppPickerState().visible(rows).map { it.name })
        assertEquals(4, AppPickerState(showSystem = true).visible(rows).size)
        assertEquals(listOf("com.whatsapp"), AppPickerState(query = "WHATS").visible(rows).map { it.pkg })
        assertEquals(listOf("com.zhiliaoapp.musically"), AppPickerState(query = "zhiliao").visible(rows).map { it.pkg })
        assertEquals(listOf(false), AppPickerState(query = "zhiliao").visible(rows).map { it.installed })
    }

    @Test fun `a typed package is checked as ScheduleRules does`() {
        assertEquals("com.example.app" to null, AppPickerState(typed = " com.example.app ").typedPackage())
        assertEquals(null, AppPickerState(typed = "not a package").typedPackage().first)
        assertEquals("Novrin Kids always works. It can't be put in a category.", AppPickerState(typed = "org.novrin.kids").typedPackage().second)
    }

    @Test fun `a quick switch of child ends on the child chosen last, not on a slower earlier load`() = runBlocking {
        val fake = FakeSchedule()
        val slow = CountDownLatch(1)
        val source = object : ScheduleSource by fake {
            override fun stored(childId: String) = fake.stored.also { if (childId == "tobi") slow.await(5, TimeUnit.SECONDS) }
        }
        val h = ScheduleScreenState(source, this, onSignedOut = {}, initialChildId = "ada", io = Dispatchers.IO)
        h.load()
        val first = h.selectChild("tobi")!!
        yield() // its load starts and waits on the slow read
        h.selectChild("ada")!!.join()
        slow.countDown()
        first.join()
        assertEquals("ada", h.state.value.childId)
        assertEquals(false, h.state.value.loading)
    }
}
