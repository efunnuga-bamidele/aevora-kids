package org.novrin.kids.data

import android.os.UserManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.kids.policy.PolicyManager
import org.novrin.kids.store.Settings
import org.novrin.kids.testing.FakeGateway
import org.novrin.kids.testing.MemoryStore
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class DataFirewallPlanTest {
    private val settings = Settings(MemoryStore())
    private val plan = DataFirewallPlan(DataDecisions(settings))
    /** Wednesday 2027-03-10, 13:00 in Lagos. */
    private val now = Instant.parse("2027-03-10T12:00:00Z").toEpochMilli()
    private val exempt = DataCandidates.exempt(setOf("com.dialer", "com.sms"))
    private val installed = listOf(
        InstalledApp("org.novrin.kids", 10_100, true),
        InstalledApp("com.dialer", 10_101, true),
        InstalledApp("com.google.android.gms", 10_102, true),
        InstalledApp("com.android.vending", 10_103, true),
        InstalledApp("com.android.providers.downloads", 10_104, true),
        InstalledApp("com.game", 10_200, true),
        InstalledApp("com.video", 10_201, true),
        InstalledApp("com.offline.notes", 10_202, false),
        InstalledApp("com.android.systemthing", 1_000, true),
    )
    private val candidates = DataCandidates.candidates(installed, exempt)

    @Test
    fun `candidates are internet apps minus this app, exempt, essentials and core system uids`() {
        assertEquals(setOf("com.game", "com.video"), candidates)
        assertTrue(DataCandidates.SYSTEM_ESSENTIALS.containsAll(setOf("com.android.phone", "com.android.mms.service",
            "com.android.captiveportallogin", "com.google.android.gms", "com.android.vending", "com.android.providers.downloads")))
        assertTrue(DataDecisions.OWN_PACKAGE in exempt && "com.dialer" in exempt)
    }

    @Test
    fun `a candidate sharing a uid with an exempt package is never blocked, as the VPN routes whole uids`() {
        settings.dataOff = true
        val shared = installed + listOf(
            InstalledApp("com.oem.dialer.addon", 10_101, true), // shares com.dialer's uid
            InstalledApp("com.oem.store.helper", 10_103, true), // shares the Play Store's uid
        )
        val candidates = DataCandidates.candidates(shared, exempt)
        assertEquals(setOf("com.game", "com.video"), candidates)
        assertEquals(setOf("com.game", "com.video"), plan.blocked(NetworkKind.MOBILE, candidates, snapshot(), now))
    }

    @Test
    fun `nothing to block tears the tunnel down and clears a stale always-on, with or without a running service`() {
        val gateway = FakeGateway(isDeviceOwner = true)
        val policy = PolicyManager(gateway, settings)
        val tunnel = RecordingTunnel()

        gateway.alwaysOnVpnSet = true
        FirewallDriver.drive(emptySet(), null, gateway, policy)
        assertFalse(gateway.alwaysOnVpnSet)
        assertTrue(UserManager.DISALLOW_CONFIG_VPN in gateway.restrictions)

        gateway.alwaysOnVpnSet = true
        FirewallDriver.drive(emptySet(), tunnel, gateway, policy)
        assertFalse(gateway.alwaysOnVpnSet)
        assertEquals(listOf(emptySet<String>()), tunnel.applied)
    }

    @Test
    fun `something to block is routed into a running tunnel, or starts the firewall`() {
        val gateway = FakeGateway(isDeviceOwner = true)
        val policy = PolicyManager(gateway, settings)
        val tunnel = RecordingTunnel()

        FirewallDriver.drive(setOf("com.game"), tunnel, gateway, policy)
        assertEquals(listOf(setOf("com.game")), tunnel.applied)
        FirewallDriver.drive(setOf("com.game"), null, gateway, policy)
        assertTrue(gateway.alwaysOnVpnSet)
    }

    @Test
    fun `a release that lands during an evaluation is not undone by it`() {
        val gateway = FakeGateway(isDeviceOwner = true)
        val policy = PolicyManager(gateway, settings)
        val tunnel = RecordingTunnel()
        // The evaluation decided to block com.game; then the release marked the phone released (still Device Owner).
        settings.released = true
        FirewallDriver.drive(setOf("com.game"), tunnel, gateway, policy)
        FirewallDriver.drive(setOf("com.game"), null, gateway, policy)
        assertEquals(listOf(emptySet<String>()), tunnel.applied)
        assertFalse(gateway.alwaysOnVpnSet)
        assertFalse(UserManager.DISALLOW_CONFIG_VPN in gateway.restrictions)

        // Device Owner given up meanwhile: the same.
        settings.released = false
        gateway.isDeviceOwner = false
        FirewallDriver.drive(setOf("com.game"), tunnel, gateway, policy)
        assertEquals(listOf(emptySet<String>(), emptySet()), tunnel.applied)
    }

    @Test
    fun `release waits for a tunnel being established, then closes it`() {
        val gateway = FakeGateway(isDeviceOwner = true)
        val policy = PolicyManager(gateway, settings)
        val entered = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val applied = java.util.Collections.synchronizedList(mutableListOf<Set<String>>())
        val tunnel = object : FirewallTunnel {
            override fun apply(blocked: Set<String>): Set<String> {
                applied += blocked
                if (blocked.isNotEmpty()) { entered.countDown(); proceed.await(5, TimeUnit.SECONDS) }
                return blocked
            }
        }
        val evaluation = thread { FirewallDriver.drive(setOf("com.game"), tunnel, gateway, policy) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val release = thread { FirewallDriver.release { tunnel } }
        release.join(300)
        assertEquals(listOf(setOf("com.game")), applied.toList()) // still waiting for the evaluation
        proceed.countDown()
        evaluation.join(5_000)
        release.join(5_000)
        assertEquals(listOf(setOf("com.game"), emptySet()), applied.toList())
    }

    @Test
    fun `on Wi-Fi nothing is blocked, even with data off`() {
        settings.dataOff = true
        assertEquals(emptySet<String>(), plan.blocked(NetworkKind.OTHER, candidates, snapshot(), now))
        assertEquals(emptySet<String>(), plan.blocked(NetworkKind.NONE, candidates, snapshot(), now))
    }

    @Test
    fun `on mobile data off blocks every candidate and never this app or an exempt one`() {
        settings.cacheRules("data_rule", """[{"kind":"strict_allow","app":"com.game","network":"mobile"}]""")
        settings.dataOff = true
        val blocked = plan.blocked(NetworkKind.MOBILE, candidates + DataDecisions.OWN_PACKAGE - exempt, snapshot(), now)
        assertEquals(setOf("com.game", "com.video"), blocked)
        assertFalse(blocked.any { it in exempt })
    }

    @Test
    fun `on mobile strict mode blocks apps without a strict_allow rule`() {
        settings.cacheRules("data_rule", """[{"kind":"strict_allow","app":"com.game","network":"mobile"}]""")
        assertEquals(setOf("com.video"), plan.blocked(NetworkKind.MOBILE, candidates, snapshot(), now))
    }

    @Test
    fun `unknown usage fails closed for apps a limit applies to`() {
        settings.cacheRules("data_rule", """[
            {"kind":"strict_allow","app":"com.game"},{"kind":"strict_allow","app":"com.video"},
            {"kind":"per_app","app":"com.video","limit_mb":20}]""")
        assertEquals(emptySet<String>(), plan.blocked(NetworkKind.MOBILE, candidates, snapshot(), now))
        assertEquals(setOf("com.video"), plan.blocked(NetworkKind.MOBILE, candidates, null, now))
    }

    @Test
    fun `usage is summed per package, shared uids go to the first package, exempt and system uids are left out`() {
        val packages = mapOf(
            10_200 to listOf("com.game", "com.game.helper"),
            10_201 to listOf("com.video"),
            10_100 to listOf("org.novrin.kids"),
            10_102 to listOf("com.google.android.gms"),
        )
        val usage = DataUsage.byPackage(
            mapOf(10_200 to 3_000_000L, 10_201 to 1_000_000L, 10_100 to 500L, 10_102 to 9_000_000L, 1_000 to 7L, 10_999 to 4L, -4 to 8L),
            packages::get, exempt,
        )
        assertEquals(mapOf("com.game" to 3_000_000L, "com.video" to 1_000_000L), usage.byApp)
        assertEquals(4_000_000L, usage.total)
    }

    @Test
    fun `a shared uid with any exempt package is not counted, whichever package comes first`() {
        val packages = mapOf(
            10_200 to listOf("com.game"),
            10_101 to listOf("com.oem.dialer.addon", "com.dialer"), // exempt dialer is not first
            10_103 to listOf("com.oem.store.helper", "com.android.vending"),
        )
        val usage = DataUsage.byPackage(mapOf(10_200 to 2_000L, 10_101 to 50_000L, 10_103 to 70_000L), packages::get, exempt)
        assertEquals(mapOf("com.game" to 2_000L), usage.byApp)
        assertEquals(2_000L, usage.total)
    }

    @Test
    fun `week and month totals drive the weekly and monthly limits, with exempt apps not counted`() {
        settings.cacheRules("data_rule", """[
            {"kind":"strict_allow","app":"com.game"},{"kind":"strict_allow","app":"com.video"},
            {"kind":"weekly","limit_mb":100},{"kind":"monthly","limit_mb":300}]""")
        val week = DataUsage.byPackage(mapOf(10_200 to 60_000_000L, 10_102 to 900_000_000L), mapOf(10_200 to listOf("com.game"),
            10_102 to listOf("com.google.android.gms"))::get, exempt)
        assertEquals(60_000_000L, week.total)
        val snap = UsageSnapshot(Usage(emptyMap()), week.total, 299_000_000L)
        assertEquals(emptySet<String>(), plan.blocked(NetworkKind.MOBILE, candidates, snap, now))
        assertEquals(candidates, plan.blocked(NetworkKind.MOBILE, candidates, snap.copy(weekBytes = 100_000_000L), now))
        assertEquals(candidates, plan.blocked(NetworkKind.MOBILE, candidates, snap.copy(monthBytes = 300_000_000L), now))
    }

    @Test
    fun `periods are Lagos day, Monday week and calendar month`() {
        assertEquals(Instant.parse("2027-03-09T23:00:00Z").toEpochMilli(), DataUsage.startOfDay(now))
        assertEquals(Instant.parse("2027-03-07T23:00:00Z").toEpochMilli(), DataUsage.startOfWeek(now))
        assertEquals(Instant.parse("2027-02-28T23:00:00Z").toEpochMilli(), DataUsage.startOfMonth(now))
        // 23:30 UTC on the 9th is already the 10th in Lagos.
        assertEquals(LocalDate.parse("2027-03-09"), DataUsageUpload.yesterday(Instant.parse("2027-03-09T23:30:00Z").toEpochMilli()))
    }

    @Test
    fun `upload rows are day totals per app with bytes over zero, queued as merge upserts that supersede`() {
        val day = LocalDate.parse("2027-03-10")
        val first = DataUsageUpload.rows("c1", "d1", day, Usage(mapOf("com.game" to 5L, "com.video" to 0L)))
        assertEquals(1, first.size)
        assertEquals(Json.parseToJsonElement(
            """{"child_id":"c1","device_id":"d1","day":"2027-03-10","app":"com.game","network":"mobile","bytes":5}"""), first[0])
        DataUsageUpload.enqueue(settings, first)
        DataUsageUpload.enqueue(settings, DataUsageUpload.rows("c1", "d1", day, Usage(mapOf("com.game" to 9L))))
        val queue = Json.parseToJsonElement(settings.uploadQueueJson!!).jsonArray.map { it.jsonObject }
        assertEquals(1, queue.size)
        val item = queue[0]
        assertEquals("/rest/v1/data_usage?on_conflict=device_id,day,app,network", (item["path"] as JsonPrimitive).content)
        assertEquals("resolution=merge-duplicates", (item["prefer"] as JsonPrimitive).content)
        assertEquals("9", (item["body"]!!.jsonObject["bytes"] as JsonPrimitive).content)
        assertFalse(item["body"]!!.jsonObject.containsKey("id"))
    }

    @Test
    fun `usage goes up at most every 15 minutes`() {
        assertTrue(DataUsageUpload.due(0L, now))
        assertFalse(DataUsageUpload.due(now - 14 * 60_000L, now))
        assertTrue(DataUsageUpload.due(now - 15 * 60_000L, now))
        assertTrue(DataUsageUpload.due(now + 60_000L, now)) // clock went back
    }

    private fun snapshot() = UsageSnapshot(Usage(emptyMap()), 0L, 0L)

    private class RecordingTunnel : FirewallTunnel {
        val applied = mutableListOf<Set<String>>()
        override fun apply(blocked: Set<String>): Set<String> { applied += blocked; return blocked }
    }
}
