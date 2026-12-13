package org.novrin.kids.policy

import android.os.UserManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.kids.policy.SafeBrowsingWatch.Verdict
import org.novrin.kids.store.Settings
import org.novrin.kids.testing.FakeGateway
import org.novrin.kids.testing.MemoryStore

class SafeBrowsingWatchTest {
    private var now = 1_800_000_000_000L
    private val settings = Settings(MemoryStore()).apply { hotpSecret = ByteArray(20) }
    private val dpm = FakeGateway(isDeviceOwner = true)
    private val policy = PolicyManager(dpm, settings, { now })
    private val watch = SafeBrowsingWatch(dpm, settings, { now })
    private val restriction = UserManager.DISALLOW_CONFIG_PRIVATE_DNS
    private val host = "example.supabase.co"

    private class Probe(var system: Boolean, var plain: Boolean) : DnsProbe {
        var calls = 0
        override fun systemResolves(host: String): Boolean { calls++; return system }
        override fun plainDnsResolves(host: String): Boolean = plain
    }

    private val privateDnsBroken = Probe(system = false, plain = true)

    private fun rules(controls: String) {
        settings.cacheRules("rule_set", """[{"child_id":"c","device_controls":$controls}]""")
        DeviceControls.parse(settings.cachedRules("rule_set")).writeFlags(settings)
    }

    private fun assertSafeBrowsingOn() {
        assertEquals(DeviceControls.SAFE_DNS_HOST, dpm.dnsHost)
        assertTrue(restriction in dpm.restrictions)
        assertTrue(settings.safeBrowsingActive)
    }

    private fun assertSafeBrowsingOff() {
        assertEquals(null, dpm.dnsHost)
        assertFalse(restriction in dpm.restrictions)
        assertFalse(settings.safeBrowsingActive)
    }

    @Test
    fun `three broken Private DNS probes suspend safe browsing for a day, until the parent changes the controls`() {
        rules("""{"safe_browsing":true}""")
        policy.applyProtections()
        assertSafeBrowsingOn()

        assertEquals(Verdict.BROKEN, watch.syncOffline(host, privateDnsBroken))
        assertEquals(Verdict.BROKEN, watch.syncOffline(host, privateDnsBroken))
        assertSafeBrowsingOn()
        assertEquals(Verdict.SUSPENDED, watch.syncOffline(host, privateDnsBroken))
        assertSafeBrowsingOff()
        assertEquals(now + SafeBrowsingWatch.SUSPEND_MS, settings.safeBrowsingSuspendedUntil)

        now += SafeBrowsingWatch.SUSPEND_MS - 60_000
        policy.applyProtections()
        assertSafeBrowsingOff()

        rules("""{"safe_browsing":true,"camera":false}""") // the parent saved the controls again
        policy.applyProtections()
        assertSafeBrowsingOn()
        assertEquals(0L, settings.safeBrowsingSuspendedUntil)
    }

    @Test
    fun `a suspension ends after 24 hours`() {
        rules("""{"safe_browsing":true}""")
        policy.applyProtections()
        repeat(3) { watch.syncOffline(host, privateDnsBroken) }
        assertSafeBrowsingOff()
        now += SafeBrowsingWatch.SUSPEND_MS
        policy.applyProtections()
        assertSafeBrowsingOn()
    }

    @Test
    fun `no internet at all, or a sync that works in between, never suspends`() {
        rules("""{"safe_browsing":true}""")
        policy.applyProtections()
        val noCredit = Probe(system = false, plain = false)
        repeat(5) { assertEquals(Verdict.NO_INTERNET, watch.syncOffline(host, noCredit)) }
        assertSafeBrowsingOn()

        watch.syncOffline(host, privateDnsBroken)
        watch.syncOffline(host, privateDnsBroken)
        watch.syncOk()
        assertEquals(Verdict.BROKEN, watch.syncOffline(host, privateDnsBroken))
        watch.syncOffline(host, noCredit)
        assertEquals(Verdict.BROKEN, watch.syncOffline(host, privateDnsBroken))
        assertEquals(Verdict.DNS_WORKS, watch.syncOffline(host, Probe(system = true, plain = true)))
        assertSafeBrowsingOn()
        assertEquals(0L, settings.safeBrowsingSuspendedUntil)
    }

    @Test
    fun `nothing is probed while Novrin's host is not set`() {
        dpm.dnsHost = "dns.example.org"
        repeat(3) { assertEquals(Verdict.NOT_OURS, watch.syncOffline(host, privateDnsBroken)) }
        assertEquals(0, privateDnsBroken.calls)
        assertEquals("dns.example.org", dpm.dnsHost)
    }

    @Test
    fun `a refused Private DNS host is not locked in and is recorded as not active`() {
        dpm.privateDnsResult = 1 // PRIVATE_DNS_SET_ERROR_HOST_NOT_SERVING
        rules("""{"safe_browsing":true}""")
        policy.applyProtections()
        assertFalse(restriction in dpm.restrictions)
        assertFalse(settings.safeBrowsingActive)

        dpm.privateDnsResult = 0
        policy.applyProtections()
        assertSafeBrowsingOn()
    }

    @Test
    fun `the plain DNS query is a well-formed A query and only a matching answer counts`() {
        val q = PlainDns.query(0x1234, "a.bc")
        assertEquals(listOf(0x12, 0x34, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 1, 'a'.code, 2, 'b'.code, 'c'.code, 0, 0, 1, 0, 1), q.map { it.toInt() and 0xff })
        fun reply(id: Int, rcode: Int, answers: Int) = byteArrayOf((id shr 8).toByte(), id.toByte(), 0x81.toByte(), (0x80 or rcode).toByte(), 0, 1, 0, answers.toByte(), 0, 0, 0, 0)
        assertTrue(PlainDns.answered(0x1234, reply(0x1234, 0, 1)))
        assertFalse(PlainDns.answered(0x1234, reply(0x1235, 0, 1)))
        assertFalse(PlainDns.answered(0x1234, reply(0x1234, 3, 1)))
        assertFalse(PlainDns.answered(0x1234, reply(0x1234, 0, 0)))
        assertFalse(PlainDns.answered(0x1234, q))
    }
}
