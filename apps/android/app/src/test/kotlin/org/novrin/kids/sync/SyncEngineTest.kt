package org.novrin.kids.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.novrin.kids.data.DataDecisions
import org.novrin.kids.rules.Commands
import org.novrin.kids.rules.DataDecision
import org.novrin.kids.rules.SignedCommand
import org.novrin.kids.store.KeyValueStore
import org.novrin.kids.store.Settings
import android.os.UserManager
import org.novrin.kids.policy.PolicyManager
import org.novrin.kids.policy.Protection
import org.novrin.kids.testing.FakeGateway
import org.novrin.kids.testing.FakeHttp
import org.novrin.kids.testing.MemoryStore
import org.novrin.kids.testing.RecordingActions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SyncEngineTest {
    private val key = ByteArray(32) { it.toByte() }
    private val deviceId = "5f0c3a8e-1b2d-4c6e-9f10-2a3b4c5d6e7f"
    private val now = Instant.parse("2027-03-10T12:00:00Z").toEpochMilli()
    private val http = FakeHttp()
    private val settings = Settings(MemoryStore())
    private val actions = RecordingActions()
    private val engine = SyncEngine(Backend(FakeHttp.BASE, "pk", http, { now }, settings), settings, actions, { now })

    private fun id(n: Int) = "00000000-0000-4000-8000-%012d".format(n)

    private fun enrol(s: Settings) {
        s.hotpSecret = ByteArray(20)
        s.deviceId = deviceId
        s.childId = "0b9a6f62-1111-4a2b-8c3d-000000000001"
        s.deviceEmail = "device@devices.novrin.invalid"
        s.devicePassword = "pw"
        s.commandKey = key
    }

    @BeforeEach
    fun setUp() {
        enrol(settings)
        http.on("POST", "/auth/v1/token?grant_type=password", 200, """{"access_token":"at","refresh_token":"rt","expires_in":3600}""")
        http.on("POST", "/rest/v1/rpc/", 204, "")
        http.on("GET", "/rest/v1/command", 200, "[]")
        http.on("GET", "/rest/v1/rule_set", 200, "[]")
        http.on("GET", "/rest/v1/data_rule", 200, "[]")
        http.on("GET", "/rest/v1/approved_contact", 200, "[]")
        http.on("GET", "/rest/v1/parent_number", 200, "[]")
    }

    private fun signed(id: String, kind: String, expires: String = "2027-03-10T18:00:00Z", extra: Map<String, Any> = emptyMap()): SignedCommand {
        val c = SignedCommand(id, deviceId, kind, extra + ("expires_at" to expires), "")
        return c.copy(signature = Commands.sign(key, c))
    }

    private fun json(c: SignedCommand) = buildJsonObject {
        put("id", c.id); put("device_id", c.deviceId); put("kind", c.kind); put("signature", c.signature)
        put("payload", buildJsonObject {
            c.payload.forEach { (k, v) -> when (v) { is String -> put(k, v); is Int -> put(k, v); is Boolean -> put(k, v) } }
        })
    }.toString()

    private fun queue(vararg cmds: String) = http.on("GET", "/rest/v1/command", 200, cmds.joinToString(",", "[", "]"))

    private fun acks() = http.requests.filter { it.url.endsWith("/rpc/device_ack_command") }.map {
        val o = Json.parseToJsonElement(it.body!!).jsonObject
        o.getValue("p_command_id").jsonPrimitive.content to o.getValue("p_status").jsonPrimitive.content
    }

    @Test
    fun `a verified command runs and is acked done, after heartbeat and before rules`() {
        queue(json(signed(id(1), "lock")))
        assertEquals(SyncEngine.Outcome.OK, engine.cycle())
        assertEquals(listOf("lock"), actions.calls)
        assertEquals(listOf(id(1) to "done"), acks())
        val paths = http.paths().filter { !it.startsWith("/auth") }
        assertTrue(paths[0].startsWith("/rest/v1/rpc/device_heartbeat"), paths.toString())
        assertTrue(paths[1].startsWith("/rest/v1/command?device_id=eq.$deviceId&status=eq.queued"), paths.toString())
        assertTrue(paths.indexOfFirst { it.startsWith("/rest/v1/rule_set") } > paths.indexOfFirst { it.contains("ack") })
        assertEquals("Bearer at", http.requests.last().headers["Authorization"])
    }

    @Test
    fun `the heartbeat reports whether the phone is protected`() {
        for (state in listOf(true, false, null)) {
            http.requests.clear()
            SyncEngine(Backend(FakeHttp.BASE, "pk", http, { now }, settings), settings, actions, { now }, isProtected = { state }).cycle()
            val beat = http.requests.first { it.url.endsWith("/rpc/device_heartbeat") }
            val sent = Json.parseToJsonElement(beat.body!!).jsonObject.getValue("p_protected")
            assertEquals(state?.toString() ?: "null", sent.toString(), "protected=$state")
        }
    }

    @Test
    fun `a tampered command is acked failed and never runs`() {
        val c = signed(id(2), "bonus", extra = mapOf("minutes" to 5))
        queue(json(c.copy(payload = c.payload + ("minutes" to 240))))
        engine.cycle()
        assertEquals(emptyList<String>(), actions.calls)
        assertEquals(listOf(id(2) to "failed"), acks())
        assertEquals(1, settings.tamperEvents)
    }

    @Test
    fun `each bad-signature command alerts the parents exactly once, an expired one never`() {
        var alerts = 0
        val e = SyncEngine(Backend(FakeHttp.BASE, "pk", http, { now }, settings), settings, actions, { now }, onTamper = { alerts++ })
        val bad = signed(id(5), "lock").copy(signature = "00".repeat(32))
        queue(json(bad), json(signed(id(6), "unlock").copy(signature = "11".repeat(32))), json(signed(id(7), "lock", expires = "2027-03-10T12:00:00Z")))
        e.cycle()
        assertEquals(2, alerts)
        e.cycle() // the same ids again: already handled, never alerted twice
        assertEquals(2, alerts)
        assertEquals(emptyList<String>(), actions.calls)
        assertEquals(3, settings.tamperEvents)
    }

    @Test
    fun `an expired command is refused`() {
        queue(json(signed(id(3), "lock", expires = "2027-03-10T12:00:00Z")))
        engine.cycle()
        assertEquals(emptyList<String>(), actions.calls)
        assertEquals(listOf(id(3) to "failed"), acks())
    }

    @Test
    fun `a command id already run is never run again`() {
        queue(json(signed(id(4), "lock")))
        engine.cycle()
        engine.cycle()
        assertEquals(listOf("lock"), actions.calls)
        assertEquals(listOf(id(4) to "done", id(4) to "done"), acks())
    }

    @Test
    fun `a bonus command adds the minutes like the SMS one`() {
        queue(json(signed(id(5), "bonus", extra = mapOf("minutes" to 30))))
        engine.cycle()
        assertEquals(listOf("bonus 30"), actions.calls)
    }

    private val dataRules = """[{"kind":"strict_allow","network":"mobile","app":"com.whatsapp","limit_mb":null},""" +
        """{"kind":"daily","network":"mobile","app":null,"limit_mb":50}]"""

    private fun blocked(usageMb: Long, at: Long) =
        DataDecisions(settings).blockedApps(listOf("com.whatsapp"), mapOf("com.whatsapp" to usageMb * 1_000_000L), 0L, 0L, at)

    @Test
    fun `data off blocks every app on mobile data, data on lifts it`() {
        http.on("GET", "/rest/v1/data_rule", 200, dataRules)
        queue(json(signed(id(6), "data", extra = mapOf("mode" to "off"))))
        engine.cycle()
        assertEquals(mapOf("com.whatsapp" to DataDecision.Reason.DATA_OFF), blocked(0, now))
        assertEquals(listOf(id(6) to "done"), acks())

        queue(json(signed(id(7), "data", extra = mapOf("mode" to "on"))))
        engine.cycle()
        assertEquals(emptyMap<String, DataDecision.Reason>(), blocked(0, now))
        assertEquals(emptyList<String>(), settings.pendingCommands)
    }

    @Test
    fun `data add raises today's limit in Lagos, and not the next Lagos day's`() {
        http.on("GET", "/rest/v1/data_rule", 200, dataRules)
        engine.cycle()
        assertEquals(mapOf("com.whatsapp" to DataDecision.Reason.DAILY_LIMIT), blocked(60, now))

        queue(json(signed(id(8), "data", extra = mapOf("mode" to "add", "mb" to 50))))
        engine.cycle()
        assertEquals(emptyMap<String, DataDecision.Reason>(), blocked(60, now))
        assertEquals(40.0, DataDecisions(settings).decide("com.whatsapp", mapOf("com.whatsapp" to 60_000_000L), 0L, 0L, now).remainingMb)

        // 23:30 UTC on the same UTC date is 00:30 the next day in Lagos: the bonus no longer applies.
        val nextLagosDay = Instant.parse("2027-03-10T23:30:00Z").toEpochMilli()
        assertEquals(mapOf("com.whatsapp" to DataDecision.Reason.DAILY_LIMIT), blocked(60, nextLagosDay))
    }

    @Test
    fun `parent numbers from the server replace the local list`() {
        settings.parentNumbers = setOf("+2348000000000")
        http.on("GET", "/rest/v1/parent_number", 200,
            """[{"phone":"0803 123 4567","can_send_sms_commands":true},{"phone":"+2348099999999","can_send_sms_commands":false},{"phone":"Mum","can_send_sms_commands":true}]""")
        http.on("GET", "/rest/v1/rule_set", 200, """[{"earn_rate":0.5}]""")
        engine.cycle()
        assertEquals(setOf("+2348031234567"), settings.parentNumbers)
        assertEquals("""[{"earn_rate":0.5}]""", settings.cachedRules("rule_set"))
    }

    @Test
    fun `offline - uploads stay queued until the network returns`() {
        val q = UploadQueue(settings)
        q.enqueue("/rest/v1/request", buildJsonObject { put("child_id", "c"); put("kind", "more_time") })
        http.offline = true
        assertEquals(SyncEngine.Outcome.OFFLINE, engine.cycle())
        assertEquals(1, q.size)

        http.offline = false
        http.on("POST", "/rest/v1/request", 201, "")
        assertEquals(SyncEngine.Outcome.OK, engine.cycle())
        assertEquals(0, q.size)
        val up = http.requests.single { it.url.endsWith("/rest/v1/request") }
        assertEquals("resolution=ignore-duplicates", up.headers["Prefer"])
        assertEquals(36, Json.parseToJsonElement(up.body!!).jsonObject.getValue("id").jsonPrimitive.content.length)
    }

    @Test
    fun `an empty or unusable parent number list keeps the local one and flags it`() {
        settings.parentNumbers = setOf("+2348031234567")
        http.on("GET", "/rest/v1/parent_number", 200, "[]")
        engine.cycle()
        assertEquals(setOf("+2348031234567"), settings.parentNumbers)
        assertTrue(settings.parentNumbersMissing)

        http.on("GET", "/rest/v1/parent_number", 200, """[{"phone":"Mum","can_send_sms_commands":true}]""")
        engine.cycle()
        assertEquals(setOf("+2348031234567"), settings.parentNumbers)
        assertTrue(settings.parentNumbersMissing)

        http.on("GET", "/rest/v1/parent_number", 200, """[{"phone":"+2348099999999","can_send_sms_commands":true}]""")
        engine.cycle()
        assertEquals(setOf("+2348099999999"), settings.parentNumbers)
        assertFalse(settings.parentNumbersMissing)
    }

    @Test
    fun `a failed sign-in ends the cycle and leaves the upload queue untouched`() {
        UploadQueue(settings).enqueue("/rest/v1/request", buildJsonObject { put("child_id", "c"); put("kind", "more_time") })
        val before = settings.uploadQueueJson
        http.on("POST", "/auth/v1/token?grant_type=password", 400, """{"error":"invalid_grant"}""")
        http.on("POST", "/rest/v1/request", 201, "")
        assertEquals(SyncEngine.Outcome.AUTH_FAILED, engine.cycle())
        assertEquals(before, settings.uploadQueueJson)
        assertTrue(http.paths().none { it.startsWith("/rest/") }, http.paths().toString())
    }

    @Test
    fun `a 401 after renewing the session ends the cycle and keeps the queue`() {
        UploadQueue(settings).enqueue("/rest/v1/request", buildJsonObject { put("child_id", "c"); put("kind", "more_time") })
        val before = settings.uploadQueueJson
        http.on("POST", "/rest/v1/", 401, "")
        http.on("GET", "/rest/v1/", 401, "")
        assertEquals(SyncEngine.Outcome.AUTH_FAILED, engine.cycle())
        assertEquals(before, settings.uploadQueueJson)
    }

    @Test
    fun `an upload refused with 403 stays queued`() {
        val q = UploadQueue(settings)
        q.enqueue("/rest/v1/request", buildJsonObject { put("child_id", "c"); put("kind", "more_time") })
        http.on("POST", "/rest/v1/request", 403, """{"code":"42501"}""")
        repeat(4) { assertEquals(SyncEngine.Outcome.OK, engine.cycle()) }
        assertEquals(1, q.size)
    }

    @Test
    fun `an upload the endpoint rejects is dropped only on the third attempt, then the next one is sent`() {
        val q = UploadQueue(settings)
        q.enqueue("/rest/v1/request", buildJsonObject { put("child_id", "c"); put("kind", "bad") })
        q.enqueue("/rest/v1/usage", buildJsonObject { put("child_id", "c"); put("minutes", 5) })
        http.on("POST", "/rest/v1/request", 422, """{"code":"23514"}""")
        http.on("POST", "/rest/v1/usage", 201, "")
        engine.cycle()
        engine.cycle()
        assertEquals(2, q.size)
        assertEquals(0, http.paths("POST").count { it == "/rest/v1/usage" })
        engine.cycle()
        assertEquals(0, q.size)
        assertEquals(3, http.paths("POST").count { it == "/rest/v1/request" })
        assertEquals(1, http.paths("POST").count { it == "/rest/v1/usage" })
    }

    @Test
    fun `rules are due on every cycle when unmetered, on mobile data only when forced or 6 hours old`() {
        val h = 60 * 60 * 1000L
        assertTrue(SyncEngine.rulesDue(metered = false, lastFetchedAt = now, now = now))
        assertTrue(SyncEngine.rulesDue(metered = true, lastFetchedAt = 0L, now = now))
        assertFalse(SyncEngine.rulesDue(metered = true, lastFetchedAt = now - 1 * h, now = now))
        assertFalse(SyncEngine.rulesDue(metered = true, lastFetchedAt = now - 6 * h + 1, now = now))
        assertTrue(SyncEngine.rulesDue(metered = true, lastFetchedAt = now - 6 * h, now = now))
        assertTrue(SyncEngine.rulesDue(metered = true, lastFetchedAt = now + h, now = now))
    }

    @Test
    fun `on mobile data the rules are fetched first, then only after an apply_rules command`() {
        val metered = SyncEngine(Backend(FakeHttp.BASE, "pk", http, { now }, settings), settings, actions, { now }, metered = { true })
        fun ruleGets() = http.paths("GET").count { it.startsWith("/rest/v1/rule_set") || it.startsWith("/rest/v1/parent_number") }
        metered.cycle()
        assertEquals(2, ruleGets())
        assertEquals(now, settings.rulesFetchedAt)
        metered.cycle()
        assertEquals(2, ruleGets())
        queue(json(signed(id(7), "apply_rules")))
        metered.cycle()
        assertEquals(4, ruleGets())
        assertEquals(listOf(id(7) to "done"), acks())
    }

    @Test
    fun `a command whose id is not a lowercase UUID is acked failed, never stored or run`() {
        val upper = "5F0C3A8E-1B2D-4C6E-9F10-2A3B4C5D6E7F"
        queue(json(signed("c1", "lock")), json(signed(upper, "lock")))
        engine.cycle()
        assertEquals(emptyList<String>(), actions.calls)
        assertEquals(emptyMap<String, String>(), settings.handledCommands)
        assertEquals(listOf("c1" to "failed", upper to "failed"), acks())
    }

    @Test
    fun `two cycles at once run a queued command only once`() {
        val cmd = id(9)
        val handledKey = MemoryStore().also { Settings(it).markCommandHandled(cmd, "done") }.map.keys.single()
        val firstDone = CountDownLatch(1)
        val store = GatedStore(handledKey, firstDone)
        enrol(Settings(store))
        queue(json(signed(cmd, "bonus", extra = mapOf("minutes" to 30))))
        val signalling = HttpClient { r -> http.send(r).also { if (r.url.endsWith("/rpc/device_ack_command")) firstDone.countDown() } }
        // Separate engines, settings and backends over one store, as two WorkManager jobs would have.
        val shared = RecordingActions()
        fun newEngine(): SyncEngine {
            val s = Settings(store)
            return SyncEngine(Backend(FakeHttp.BASE, "pk", signalling, { now }, s), s, shared, { now })
        }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val runs = listOf(newEngine(), newEngine()).map { e -> pool.submit<SyncEngine.Outcome> { e.cycle() } }
            runs.forEach { assertEquals(SyncEngine.Outcome.OK, it.get(10, TimeUnit.SECONDS)) }
        } finally {
            pool.shutdownNow()
        }
        assertEquals(listOf("bonus 30"), shared.calls.toList())
    }

    /**
     * Makes the race deterministic. Each thread's first read of the handled-commands entry is held until both
     * threads have read it (at most 1 s, which is what happens when a lock keeps the second one out); the second
     * then also waits for the first to ack. Without a lock both read "not handled" and both run the command.
     */
    private class GatedStore(private val gatedKey: String, private val firstDone: CountDownLatch) : KeyValueStore {
        private val map = ConcurrentHashMap<String, String>()
        private val arrivals = AtomicInteger()
        private val bothRead = CountDownLatch(2)
        private val gated = ThreadLocal.withInitial { false }

        override fun get(key: String): String? {
            val value = map[key]
            if (key == gatedKey && !gated.get()) {
                gated.set(true)
                val n = arrivals.incrementAndGet()
                bothRead.countDown()
                if (bothRead.await(1, TimeUnit.SECONDS) && n == 2) firstDone.await(5, TimeUnit.SECONDS)
            }
            return value
        }

        override fun put(key: String, value: String?) {
            if (value == null) map.remove(key) else map[key] = value
        }
    }

    @Test
    fun `setup_mode for 30 minutes sets the end and re-applies the protections`() {
        var changed = 0
        val e = SyncEngine(Backend(FakeHttp.BASE, "pk", http, { now }, settings), settings, actions, { now }, setupModeChanged = { changed++ })
        queue(json(signed(id(40), "setup_mode", extra = mapOf("minutes" to 30))))

        e.cycle()

        assertEquals(now + 30 * 60_000L, settings.setupModeUntil)
        assertEquals(1, changed)
        assertEquals(listOf(id(40) to "done"), acks())
    }

    @Test
    fun `setup_mode 0 ends setup mode now and blocks USB debugging and account changes again`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        val policy = PolicyManager(dpm, settings, { now })
        settings.setupModeUntil = now + 60 * 60_000L
        policy.applyProtections()
        val lifted = setOf(UserManager.DISALLOW_DEBUGGING_FEATURES, UserManager.DISALLOW_MODIFY_ACCOUNTS)
        assertTrue(dpm.restrictions.none { it in lifted })

        val e = SyncEngine(Backend(FakeHttp.BASE, "pk", http, { now }, settings), settings, actions, { now },
            setupModeChanged = { policy.applyProtections() })
        queue(json(signed(id(41), "setup_mode", extra = mapOf("minutes" to 0))))
        e.cycle()

        assertFalse(settings.isSetupMode(now))
        assertEquals(Protection.entries.map { it.restriction }.toSet(), dpm.restrictions)
        assertEquals(listOf(id(41) to "done"), acks())
    }

    @Test
    fun `approve_install opens the install window from now and lifts the install block`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        val policy = PolicyManager(dpm, settings, { now })
        policy.applyProtections()
        var told: Pair<String, Int>? = null
        val e = SyncEngine(Backend(FakeHttp.BASE, "pk", http, { now }, settings), settings, actions, { now },
            installApproved = { name, minutes -> told = name to minutes; policy.applyProtections() })
        queue(json(signed(id(42), "approve_install", extra = mapOf("app_name" to "Duolingo", "minutes" to 60, "package" to "com.duolingo"))))

        e.cycle()

        assertEquals(now + 60 * 60_000L, settings.installApprovedUntil)
        assertEquals("Duolingo", settings.installApprovedApp)
        assertEquals("Duolingo" to 60, told)
        assertFalse(UserManager.DISALLOW_INSTALL_APPS in dpm.restrictions)
        assertEquals(listOf(id(42) to "done"), acks())
    }

    @Test
    fun `approve_install saves the installed packages as the window's snapshot`() {
        val e = SyncEngine(Backend(FakeHttp.BASE, "pk", http, { now }, settings), settings, actions, { now },
            installedPackages = { setOf("com.android.chrome", "org.novrin.kids") })
        queue(json(signed(id(44), "approve_install", extra = mapOf("app_name" to "Duolingo", "minutes" to 60))))

        e.cycle()

        assertEquals(setOf("com.android.chrome", "org.novrin.kids"), settings.installApprovedSnapshot)
        assertEquals(60, settings.installApprovedMinutes)
        assertEquals(listOf(id(44) to "done"), acks())
    }

    @Test
    fun `an approve_install whose re-apply fails closes the window again`() {
        val e = SyncEngine(Backend(FakeHttp.BASE, "pk", http, { now }, settings), settings, actions, { now },
            installApproved = { _, _ -> throw IllegalStateException("no WorkManager") })
        queue(json(signed(id(45), "approve_install", extra = mapOf("app_name" to "Duolingo", "minutes" to 60))))

        e.cycle()

        assertEquals(0L, settings.installApprovedUntil)
        assertFalse(settings.isInstallApproved(now))
        assertEquals(listOf(id(45) to "failed"), acks())
    }

    @Test
    fun `an approve_install changed after signing opens nothing`() {
        var told = 0
        val e = SyncEngine(Backend(FakeHttp.BASE, "pk", http, { now }, settings), settings, actions, { now },
            installApproved = { _, _ -> told++ })
        val cmd = signed(id(43), "approve_install", extra = mapOf("app_name" to "Duolingo", "minutes" to 60))
        queue(json(cmd.copy(payload = cmd.payload + ("minutes" to 240)))) // the window stretched after signing

        e.cycle()

        assertEquals(0L, settings.installApprovedUntil)
        assertEquals(0, told)
        assertEquals(listOf(id(43) to "failed"), acks())
    }

    // ---------- release ----------

    private fun releaseSetup(dpm: FakeGateway): Pair<PolicyManager, SyncEngine> {
        val policy = PolicyManager(dpm, settings, { now })
        policy.applyProtections()
        policy.grantSmsPermission()
        policy.lock()
        val e = SyncEngine(Backend(FakeHttp.BASE, "pk", http, { now }, settings), settings, policy, { now },
            setupModeChanged = { policy.applyProtections() }, released = { policy.release() })
        return policy to e
    }

    @Test
    fun `release clears every restriction, the uninstall block and the suspended apps, then clears Device Owner`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        val (_, e) = releaseSetup(dpm)
        dpm.restrictions += "no_old_version_restriction"
        assertTrue(dpm.uninstallBlockedFlag && dpm.userControlDisabledFlag && dpm.suspended.isNotEmpty())
        queue(json(signed(id(50), "release")))

        assertEquals(SyncEngine.Outcome.RELEASED, e.cycle())

        assertEquals(emptySet<String>(), dpm.restrictions)
        assertFalse(dpm.uninstallBlockedFlag)
        assertFalse(dpm.userControlDisabledFlag)
        assertEquals(emptySet<String>(), dpm.suspended)
        assertEquals(emptySet<String>(), dpm.granted)
        assertTrue(dpm.deviceOwnerCleared)
        assertEquals("clearDeviceOwner", dpm.log.last())
        assertEquals(listOf(id(50) to "done"), acks())
        assertTrue(settings.released)
        assertFalse(settings.locked)
        assertEquals(null, settings.commandKey)
        assertEquals(null, settings.hotpSecret)
        assertEquals(null, settings.deviceId)
        assertEquals(null, settings.devicePassword)
    }

    @Test
    fun `a failing undo step does not stop the others or clearing Device Owner`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        val (policy, _) = releaseSetup(dpm)
        dpm.failing += setOf("setUninstallBlocked", "setPackagesSuspended", "resetRuntimePermission")

        val failed = policy.release()

        // SMS receive and send, notifications and the three location permissions are handed back in separate steps (Locate): 1 + 1 + 1 + 5.
        assertEquals(8, failed.size, failed.toString())
        assertEquals(emptySet<String>(), dpm.restrictions)
        assertFalse(dpm.userControlDisabledFlag)
        assertTrue(dpm.deviceOwnerCleared)
    }

    @Test
    fun `the release is acked done before anything is undone`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        val policy = PolicyManager(dpm, settings, { now })
        policy.applyProtections()
        var acksAtUndo = -1
        val e = SyncEngine(Backend(FakeHttp.BASE, "pk", http, { now }, settings), settings, policy, { now },
            released = { acksAtUndo = acks().size; policy.release() })
        dpm.log.clear()
        queue(json(signed(id(51), "release")))

        e.cycle()

        assertEquals(1, acksAtUndo)
        assertTrue(dpm.restrictions.isEmpty() && dpm.deviceOwnerCleared)
    }

    @Test
    fun `a release whose ack fails still releases the phone`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        val (_, e) = releaseSetup(dpm)
        http.on("POST", "/rest/v1/rpc/device_ack_command", 500, "{}")
        queue(json(signed(id(52), "release")))

        assertEquals(SyncEngine.Outcome.RELEASED, e.cycle())

        assertTrue(dpm.deviceOwnerCleared)
        assertEquals(null, settings.commandKey)
    }

    @Test
    fun `after a release no further command runs, in the same batch or a later cycle`() {
        queue(json(signed(id(53), "release")), json(signed(id(54), "lock")))
        var released = 0
        val e = SyncEngine(Backend(FakeHttp.BASE, "pk", http, { now }, settings), settings, actions, { now }, released = { released++ })

        assertEquals(SyncEngine.Outcome.RELEASED, e.cycle())
        queue(json(signed(id(55), "lock")))
        assertEquals(SyncEngine.Outcome.NOT_ENROLLED, e.cycle())

        assertEquals(1, released)
        assertEquals(emptyList<String>(), actions.calls)
        assertEquals(listOf(id(53) to "done"), acks())
    }

    @Test
    fun `a release with an extra key or past its expiry is refused and changes nothing`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        val (_, e) = releaseSetup(dpm)
        queue(json(signed(id(56), "release", extra = mapOf("minutes" to 5))), json(signed(id(57), "release", expires = "2027-03-10T12:00:00Z")))

        e.cycle()

        assertEquals(listOf(id(56) to "failed", id(57) to "failed"), acks())
        assertFalse(dpm.deviceOwnerCleared)
        assertFalse(settings.released)
        assertEquals(Protection.entries.map { it.restriction }.toSet(), dpm.restrictions)
    }

    @Test
    fun `a release cut short before Device Owner was cleared is finished by the next re-apply, never re-locked`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        val policy = PolicyManager(dpm, settings, { now })
        policy.applyProtections()
        settings.released = true // the process died here

        assertFalse(policy.applyProtections())

        assertEquals(emptySet<String>(), dpm.restrictions)
        assertFalse(dpm.uninstallBlockedFlag)
        assertTrue(dpm.deviceOwnerCleared)
    }

    // ---------- locate ----------

    private fun locateEngine(fix: Fix?) =
        SyncEngine(Backend(FakeHttp.BASE, "pk", http, { now }, settings), settings, actions, { now }, locator = { fix })

    @Test
    fun `locate uploads one device_location row with only the contract fields and acks done`() {
        http.on("POST", "/rest/v1/device_location", 201, "")
        queue(json(signed(id(60), "locate")))

        locateEngine(Fix(6.5244, 3.3792, 12.5, now - 5_000)).cycle()

        val ups = http.requests.filter { it.url.contains("/rest/v1/device_location") }
        assertEquals(1, ups.size)
        assertEquals("${FakeHttp.BASE}/rest/v1/device_location?on_conflict=device_id", ups[0].url)
        assertEquals("resolution=merge-duplicates", ups[0].headers["Prefer"])
        val row = Json.parseToJsonElement(ups[0].body!!).jsonObject
        assertEquals(setOf("device_id", "lat", "lng", "accuracy_m", "at"), row.keys)
        assertEquals(deviceId, row.getValue("device_id").jsonPrimitive.content)
        assertEquals("2027-03-10T11:59:55Z", row.getValue("at").jsonPrimitive.content)
        assertEquals(listOf(id(60) to "done"), acks())
    }

    @Test
    fun `locate with no fix uploads nothing and acks failed`() {
        queue(json(signed(id(61), "locate")))

        locateEngine(null).cycle()

        assertTrue(http.requests.none { it.url.contains("device_location") })
        assertEquals(listOf(id(61) to "failed"), acks())
    }

    // ---------- installed apps ----------

    private class FakeApps(var launchable: List<InstalledApp>, val all: Map<String, InstalledApp>) : AppSource {
        override fun launchable() = launchable
        override fun app(pkg: String) = all[pkg]
    }

    private val game = InstalledApp("com.game", "Game", false)
    private val dialer = InstalledApp("com.dialer", "Phone", true)
    private val self = InstalledApp("org.novrin.kids", "Novrin Kids", false)
    private val banned = InstalledApp("com.banned", "Banned", false)
    private val appSource = FakeApps(listOf(game, dialer, self), mapOf("com.banned" to banned))
    private var clockNow = now
    private var onMobile = false

    private fun appsEngine() = SyncEngine(Backend(FakeHttp.BASE, "pk", http, { clockNow }, settings), settings, actions, { clockNow },
        metered = { onMobile }, apps = appSource)

    private fun appPosts() = http.requests.filter { it.method == "POST" && it.url.contains("/rest/v1/device_app") }

    private fun appDeletes() = http.requests.filter { it.method == "DELETE" && it.url.contains("/rest/v1/device_app") }

    @BeforeEach
    fun appRoutes() {
        http.on("POST", "/rest/v1/device_app", 201, "")
        http.on("DELETE", "/rest/v1/device_app", 204, "")
    }

    @Test
    fun `the app list includes apps Novrin hid for a ban, never Novrin itself, and deletes packages gone`() {
        settings.controlsHidden = setOf("com.banned")

        appsEngine().cycle()

        val post = appPosts().single()
        assertEquals("${FakeHttp.BASE}/rest/v1/device_app?on_conflict=device_id,package", post.url)
        assertEquals("resolution=merge-duplicates", post.headers["Prefer"])
        val rows = Json.parseToJsonElement(post.body!!).jsonArray.map { it.jsonObject }
        assertEquals(listOf("com.banned", "com.dialer", "com.game"), rows.map { it.getValue("package").jsonPrimitive.content })
        assertEquals(setOf("device_id", "package", "label", "system"), rows[0].keys)
        assertEquals("true", rows[1].getValue("system").jsonPrimitive.content)
        assertEquals("${FakeHttp.BASE}/rest/v1/device_app?device_id=eq.$deviceId&package=not.in.(com.banned,com.dialer,com.game)",
            appDeletes().single().url)
    }

    @Test
    fun `the app list is uploaded once a day unless it changes`() {
        appsEngine().cycle()
        clockNow = now + 60 * 60_000L
        appsEngine().cycle()
        assertEquals(1, appPosts().size)

        appSource.launchable = appSource.launchable + banned
        appsEngine().cycle()
        assertEquals(2, appPosts().size)

        clockNow += SyncEngine.APPS_INTERVAL_MS
        appsEngine().cycle()
        assertEquals(3, appPosts().size)
    }

    @Test
    fun `on mobile data the app list is uploaded only if never uploaded`() {
        onMobile = true
        appsEngine().cycle()
        assertEquals(1, appPosts().size)

        appSource.launchable = appSource.launchable + banned
        clockNow += SyncEngine.APPS_INTERVAL_MS
        appsEngine().cycle()
        assertEquals(1, appPosts().size)

        onMobile = false
        appsEngine().cycle()
        assertEquals(2, appPosts().size)
    }
}
