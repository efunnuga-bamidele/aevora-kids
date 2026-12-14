package org.novrin.parent.notify

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.parent.data.Decision
import org.novrin.parent.data.RequestItem
import org.novrin.parent.data.RequestsPage
import org.novrin.parent.data.RequestsSource

class RequestNotifierTest {
    private var pending = listOf<RequestItem>()
    private var loads = 0
    private val source = object : RequestsSource {
        override fun load(): RequestsPage = RequestsPage(mapOf("c1" to "Ada"), pending, emptyList()).also { loads++ }
        override fun decide(id: String, approve: Boolean) = Decision("", false)
    }
    private val store = object : NotifiedIds {
        var ids = setOf<String>()
        override fun load() = ids
        override fun save(ids: Set<String>) { this.ids = ids }
    }
    private val posted = mutableListOf<Pair<String, String>>()
    private fun notifier(signedIn: Boolean = true) = RequestNotifier({ signedIn }, source, store) { id, title, _ -> posted += id to title }
    private fun req(id: String) = RequestItem(id, "c1", "more_time", null, "pending", "2027-01-15T07:00:00Z")

    @Test fun `notifies each waiting request once, and only new ones on the next check`() {
        pending = listOf(req("r1"))
        assertEquals(1, notifier().run())
        assertEquals(listOf("r1" to "Ada asks: More screen time"), posted)

        pending = listOf(req("r1"), req("r2"))
        assertEquals(1, notifier().run())
        assertEquals(listOf("r1", "r2"), posted.map { it.first })

        assertEquals(0, notifier().run())
        assertEquals(2, posted.size)
        assertEquals(setOf("r1", "r2"), store.ids)
    }

    @Test fun `does nothing when signed out`() {
        pending = listOf(req("r1"))
        assertEquals(0, notifier(signedIn = false).run())
        assertEquals(0, loads)
        assertEquals(emptyList<Any>(), posted)
    }

    @Test fun `notifications need no permission below Android 13, need it from 13, and never show when turned off`() {
        assertTrue(mayNotify(29, permissionGranted = false, appEnabled = true, channelEnabled = true))
        assertTrue(mayNotify(32, permissionGranted = false, appEnabled = true, channelEnabled = true))
        assertFalse(mayNotify(33, permissionGranted = false, appEnabled = true, channelEnabled = true))
        assertTrue(mayNotify(33, permissionGranted = true, appEnabled = true, channelEnabled = true))
        assertFalse(mayNotify(29, permissionGranted = false, appEnabled = false, channelEnabled = true))
        assertFalse(mayNotify(34, permissionGranted = true, appEnabled = true, channelEnabled = false))
    }
}
