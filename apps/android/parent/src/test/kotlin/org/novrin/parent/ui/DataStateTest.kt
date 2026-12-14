package org.novrin.parent.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.parent.auth.SignIn
import org.novrin.parent.data.ChildNameRow
import org.novrin.parent.data.DataSource
import org.novrin.parent.domain.DataRules
import org.novrin.parent.domain.ScheduleRules
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private class FakeData : DataSource {
    var stored = mutableListOf(
        DataRules.StoredRule("r1", DataRules.Rule("daily", limitMb = 200)),
        DataRules.StoredRule("r2", DataRules.Rule("strict_allow", app = "com.whatsapp")),
    )
    val saved = mutableListOf<Pair<String, DataRules.Rule>>()
    val removed = mutableListOf<Pair<String, String>>()
    val usageCalls = mutableListOf<List<String>>()
    var told = true
    var fail: Exception? = null
    override fun children() = listOf(ChildNameRow("ada", "Ada"), ChildNameRow("tobi", "Tobi"))
    override fun rules(childId: String, network: String) = stored.toList()
    override fun usage(childId: String, network: String, fromDay: String, toDay: String): List<DataRules.Usage> {
        usageCalls += listOf(childId, network, fromDay, toDay)
        return if (fromDay == toDay) {
            listOf(DataRules.Usage("com.whatsapp", 3_000_000, "d1"), DataRules.Usage("com.tiktok", 5_000_000, "d1"), DataRules.Usage("com.whatsapp", 4_000_000, "d2"))
        } else {
            listOf(DataRules.Usage("com.whatsapp", 50_000_000))
        }
    }
    override fun apps(childId: String) = listOf(
        ScheduleRules.Reported("com.whatsapp", "WhatsApp", false),
        ScheduleRules.Reported("com.android.settings", "Settings", true),
        ScheduleRules.Reported(ScheduleRules.NOVRIN_PACKAGE, "Novrin Kids", false),
    )
    override fun save(childId: String, rule: DataRules.Rule): Boolean {
        fail?.let { throw it }
        saved += childId to rule
        return told
    }
    override fun remove(childId: String, ruleId: String): Boolean {
        fail?.let { throw it }
        removed += childId to ruleId
        stored.removeAll { it.id == ruleId }
        return told
    }
    override fun issueToActiveDevices(childId: String, kind: String) = true
}

class DataStateTest {
    private fun holder(fake: FakeData, scope: CoroutineScope) =
        DataScreenState(fake, scope, onSignedOut = {}, initialChildId = "tobi", io = Dispatchers.Unconfined, today = { "2026-12-14" })

    @Test fun `loads mobile data usage for today and this month, with each app's usage under its reported name`() = runBlocking {
        val fake = FakeData()
        val h = holder(fake, this)
        h.load()
        val s = h.state.value
        assertEquals(listOf(listOf("tobi", "mobile", "2026-12-14", "2026-12-14"), listOf("tobi", "mobile", "2026-12-01", "2026-12-14")), fake.usageCalls)
        assertEquals(listOf(DataScreenState.AppUsageRow("com.whatsapp", "WhatsApp", 7.0), DataScreenState.AppUsageRow("com.tiktok", "com.tiktok", 5.0)), s.usageToday)
        assertEquals("12 MB", DataRules.formatMb(s.todayMb))
        assertEquals("50 MB", DataRules.formatMb(s.monthMb))
        assertEquals(DataRules.DayLimit(200, "daily"), s.dayLimit)
        assertTrue(s.strictOn)
    }

    @Test fun `allowing an app saves exactly one strict_allow rule, and stopping removes exactly its rule`() = runBlocking {
        val fake = FakeData()
        val h = holder(fake, this)
        h.load()
        h.setAllowed("com.android.settings", true).job!!.join()
        assertEquals(listOf("tobi" to DataRules.Rule("strict_allow", "mobile", app = "com.android.settings")), fake.saved)
        assertTrue(fake.removed.isEmpty())
        h.setAllowed("com.whatsapp", false).job!!.join()
        assertEquals(listOf("tobi" to "r2"), fake.removed)
        assertEquals(1, fake.saved.size)
        // Re-read after the save: the row is gone from the list.
        assertNull(h.state.value.allowRows.first { it.pkg == "com.whatsapp" }.ruleId)
    }

    @Test fun `a picked app must be on the list the screen loaded, else the error shows and nothing is saved`() = runBlocking {
        val fake = FakeData()
        val h = holder(fake, this)
        h.load()
        // Novrin Kids is reported by the phone but never offered in the picker; com.gone is not reported at all.
        for (pick in listOf(ScheduleRules.NOVRIN_PACKAGE, "com.gone")) {
            val r = h.addAppLimit(pick, typed = "", limitMb = "50")
            assertEquals(DataScreenState.NOT_LISTED, r.errors["app"])
            assertNull(r.job)
        }
        assertTrue(fake.saved.isEmpty())
        h.addAppLimit("com.whatsapp", typed = "", limitMb = "50").job!!.join()
        h.addAppLimit("", typed = "com.typed.app", limitMb = "20").job!!.join()
        assertEquals(
            listOf(DataRules.Rule("per_app", "mobile", app = "com.whatsapp", limitMb = 50), DataRules.Rule("per_app", "mobile", app = "com.typed.app", limitMb = 20)),
            fake.saved.map { it.second },
        )
    }

    @Test fun `a save says whether the phones were told, and a failed write says it was not saved`() = runBlocking {
        val fake = FakeData()
        val h = holder(fake, this)
        h.load()
        h.saveLimit(DataRules.Form("monthly", limitMb = "1000")).job!!.join()
        assertEquals(ScheduleLabels.SAVED, h.state.value.message)
        assertEquals(DataRules.Rule("monthly", "mobile", limitMb = 1000), fake.saved.single().second)
        h.messageShown()
        fake.told = false
        h.saveLimit(DataRules.Form("window", from = "16:00", to = "18:00")).job!!.join()
        assertEquals(ScheduleLabels.NOT_TOLD, h.state.value.message)
        fake.fail = IllegalStateException("write failed")
        h.saveLimit(DataRules.Form("daily", limitMb = "100")).job!!.join()
        assertEquals(ScheduleLabels.NOT_SAVED, h.state.value.message)
        fake.fail = IOException("offline")
        h.saveLimit(DataRules.Form("daily", limitMb = "100")).job!!.join()
        assertEquals(SignIn.OFFLINE, h.state.value.message)
        assertTrue(!h.state.value.saving)
        assertEquals(2, fake.saved.size)
    }

    @Test fun `form errors use the website's wording and save nothing`() = runBlocking {
        val fake = FakeData()
        val h = holder(fake, this)
        h.load()
        assertEquals("Enter a whole number of MB from 0 to 100000.", h.saveLimit(DataRules.Form("daily", limitMb = "lots")).errors["limit_mb"])
        assertEquals("The start time must be before the end time.", h.saveLimit(DataRules.Form("window", from = "18:00", to = "16:00")).errors["window"])
        assertEquals("Choose a day of the week.", h.saveLimit(DataRules.Form("weekday", limitMb = "5")).errors["weekday"])
        assertTrue(fake.saved.isEmpty())
    }

    @Test fun `a quick switch of child ends on the child chosen last, not on a slower earlier load`() = runBlocking {
        val fake = FakeData()
        val slow = CountDownLatch(1)
        val source = object : DataSource by fake {
            override fun rules(childId: String, network: String) = fake.rules(childId, network).also { if (childId == "ada") slow.await(5, TimeUnit.SECONDS) }
        }
        val h = DataScreenState(source, this, onSignedOut = {}, initialChildId = "tobi", io = Dispatchers.IO, today = { "2026-12-14" })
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
