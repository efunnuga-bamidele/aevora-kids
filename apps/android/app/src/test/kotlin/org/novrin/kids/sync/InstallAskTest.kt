package org.novrin.kids.sync

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.kids.store.Settings
import org.novrin.kids.testing.MemoryStore

class InstallAskTest {
    private val child = "0b9a6f62-1111-4a2b-8c3d-000000000001"
    private val hour = InstallAsk.WINDOW_MS

    private fun ok(b: InstallAsk.Built): JsonObject = (b as InstallAsk.Built.Ok).body
    private fun refused(b: InstallAsk.Built) = assertTrue(b is InstallAsk.Built.Refused, "expected a refusal, got $b")
    private fun detail(b: JsonObject) = b.getValue("detail").jsonObject

    private fun enrolled() = Settings(MemoryStore()).apply { hotpSecret = ByteArray(20); childId = child }

    @Test
    fun `a valid ask names the child, the kind and the trimmed app`() {
        val body = ok(InstallAsk.build(child, "  Minecraft ", " com.mojang.minecraftpe "))
        assertEquals(JsonPrimitive(child), body["child_id"])
        assertEquals(JsonPrimitive("install_app"), body["kind"])
        assertEquals(JsonPrimitive("Minecraft"), detail(body)["app_name"])
        assertEquals(JsonPrimitive("com.mojang.minecraftpe"), detail(body)["package"])
    }

    @Test
    fun `a blank package is left out`() {
        assertNull(detail(ok(InstallAsk.build(child, "Duolingo", "   ")))["package"])
    }

    @Test
    fun `a blank name is refused`() {
        refused(InstallAsk.build(child, "   ", ""))
        refused(InstallAsk.build(child, "", "com.example.app"))
    }

    @Test
    fun `control characters in the name are refused`() {
        refused(InstallAsk.build(child, "Mine\ncraft", ""))
        refused(InstallAsk.build(child, "Mine\u0007craft", ""))
        refused(InstallAsk.build(child, "Mine\u007fcraft", ""))
    }

    @Test
    fun `a name over 100 characters is refused`() {
        refused(InstallAsk.build(child, "a".repeat(101), ""))
        ok(InstallAsk.build(child, "a".repeat(100), ""))
    }

    @Test
    fun `a package that is not a package name is refused, not dropped`() {
        refused(InstallAsk.build(child, "Minecraft", "minecraft"))
        refused(InstallAsk.build(child, "Minecraft", "com.mojang minecraft"))
        refused(InstallAsk.build(child, "Minecraft", "1com.example"))
    }

    @Test
    fun `five asks an hour, then a wait`() {
        val now = 10 * hour
        assertTrue(InstallAsk.allowed(List(4) { now - it * 60_000L }, now))
        assertFalse(InstallAsk.allowed(List(5) { now - it * 60_000L }, now))
        // An ask an hour old no longer counts.
        assertTrue(InstallAsk.allowed(List(4) { now - it * 60_000L } + (now - hour), now))
        // Times far ahead (the clock was set back) are dropped.
        assertTrue(InstallAsk.allowed(List(5) { now + 2 * hour }, now))
    }

    @Test
    fun `ask queues the request and the sixth ask in an hour is refused`() {
        val s = enrolled()
        val now = 10 * hour
        repeat(5) { i -> assertTrue(InstallAsk.ask(s, "App $i", "", now + i).ok) }
        assertEquals(5, UploadQueue(s).size)
        val item = UploadQueue(s).peek()!!
        assertEquals(JsonPrimitive(InstallAsk.PATH), item["path"])
        assertEquals(JsonPrimitive("App 0"), item.getValue("body").jsonObject.getValue("detail").jsonObject["app_name"])
        val sixth = InstallAsk.ask(s, "App 5", "", now + 10)
        assertFalse(sixth.ok)
        assertEquals(5, UploadQueue(s).size)
        assertTrue(InstallAsk.ask(s, "App 5", "", now + hour + 1).ok)
    }

    @Test
    fun `a refused ask is not queued and does not count`() {
        val s = enrolled()
        assertFalse(InstallAsk.ask(s, " ", "", 0L).ok)
        assertEquals(0, UploadQueue(s).size)
        assertEquals(emptyList<Long>(), s.installAskTimes)
    }

    @Test
    fun `a phone that is not linked cannot ask`() {
        val r = InstallAsk.ask(Settings(MemoryStore()), "Minecraft", "", 0L)
        assertFalse(r.ok)
        assertEquals(InstallAsk.NOT_LINKED, r.message)
    }

    @Test
    fun `approval notice text`() {
        assertEquals("Approved: you can install Minecraft now, for 60 minutes.", InstallAsk.approvedText("Minecraft", 60))
        assertEquals("Approved: you can install Minecraft now, for 1 minute.", InstallAsk.approvedText("Minecraft", 1))
    }
}
