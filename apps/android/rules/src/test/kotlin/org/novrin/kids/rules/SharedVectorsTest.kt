package org.novrin.kids.rules

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import java.io.File
import java.time.LocalDateTime

/**
 * Runs every case in the shared/test-vectors JSON files, the cross-platform contract for SHARED_RULES.md.
 * The directory comes from the `novrin.testVectorsDir` system property set in rules/build.gradle.kts.
 */
class SharedVectorsTest {

    private fun load(name: String): JsonObject {
        val dir = System.getProperty("novrin.testVectorsDir")
            ?: error("system property novrin.testVectorsDir is not set")
        val file = File(dir, name)
        check(file.isFile) { "test vector file not found: ${file.absolutePath}" }
        return Json.parseToJsonElement(file.readText()).jsonObject
    }

    private fun JsonObject.cases(key: String) = getValue(key).jsonArray.map { it.jsonObject }.also {
        check(it.isNotEmpty()) { "no cases under $key" }
    }

    private fun JsonObject.str(key: String): String? =
        get(key)?.takeUnless { it is JsonNull }?.jsonPrimitive?.content

    private val codes by lazy { load("codes.json") }
    private val key by lazy { codes.str("secret_ascii")!!.toByteArray(Charsets.US_ASCII) }

    // ---------- codes.json ----------

    @TestFactory
    fun hotp(): List<DynamicTest> = codes.cases("hotp").map { v ->
        dynamicTest("hotp counter=${v["counter"]}") {
            assertEquals(v.str("code"), Codes.hotp(key, v.getValue("counter").jsonPrimitive.long))
        }
    }

    @TestFactory
    fun totp(): List<DynamicTest> = codes.cases("totp").map { v ->
        dynamicTest("totp t=${v["unix_seconds"]}") {
            assertEquals(v.str("code"), Codes.totp(key, v.getValue("unix_seconds").jsonPrimitive.long))
        }
    }

    @TestFactory
    fun hotpAccept(): List<DynamicTest> = codes.cases("hotp_accept").map { v ->
        dynamicTest("hotp_accept: ${v.str("why")}") {
            val expected = v.getValue("accepted_counter").jsonPrimitive.longOrNull
            // Default window on purpose: the vectors pin the look-ahead window of 20.
            assertEquals(expected, Codes.acceptHotp(key, v.getValue("last_used").jsonPrimitive.long, v.str("code")!!))
        }
    }

    @TestFactory
    fun totpAccept(): List<DynamicTest> = codes.cases("totp_accept").map { v ->
        dynamicTest("totp_accept: ${v.str("why")}") {
            assertEquals(
                v.getValue("accepted").jsonPrimitive.boolean,
                Codes.acceptTotp(key, v.getValue("unix_seconds").jsonPrimitive.long, v.str("code")!!),
            )
        }
    }

    @TestFactory
    fun parseSms(): List<DynamicTest> = codes.cases("parse_sms").map { v ->
        dynamicTest("parse_sms \"${v.str("text")}\"") {
            val expect = v.getValue("expect").jsonObject
            val r = SmsParser.parse(v.str("text")!!)
            assertEquals(expect.str("result"), r.status.wire)
            assertEquals(expect.str("command"), r.command?.name)
            assertEquals(expect.str("argument"), r.argument)
            assertEquals(expect.str("code"), r.code)
        }
    }

    @TestFactory
    fun normalisePhone(): List<DynamicTest> = codes.cases("normalise_phone").map { v ->
        dynamicTest("normalise_phone ${v.str("raw")}") {
            assertEquals(v.str("expect"), Phone.normalise(v.str("raw")!!))
        }
    }

    // ---------- rewards.json ----------

    private val rewards by lazy { load("rewards.json") }

    @TestFactory
    fun earnedMinutes(): List<DynamicTest> = rewards.cases("earned_minutes").map { v ->
        dynamicTest("earned_minutes $v") {
            assertEquals(
                v.getValue("expect").jsonPrimitive.int,
                Rewards.earnedMinutes(
                    v.getValue("active_minutes").jsonPrimitive.int,
                    v.getValue("quiz_score").jsonPrimitive.intOrNull,
                    v.getValue("earn_rate").jsonPrimitive.double,
                ),
            )
        }
    }

    @TestFactory
    fun spendAllowed(): List<DynamicTest> = rewards.cases("spend_allowed").map { v ->
        dynamicTest("spend_allowed $v") {
            fun i(k: String) = v.getValue(k).jsonPrimitive.int
            assertEquals(
                i("expect"),
                Rewards.spendAllowed(i("used_today"), i("daily_cap"), i("requested"), i("balance"), v.getValue("bedtime").jsonPrimitive.boolean),
            )
        }
    }

    @TestFactory
    fun rolloverExpired(): List<DynamicTest> = rewards.cases("rollover_expired").map { v ->
        dynamicTest("rollover_expired $v") {
            assertEquals(
                v.getValue("expect").jsonPrimitive.int,
                Rewards.rolloverExpired(v.getValue("balance").jsonPrimitive.int, v.getValue("rollover_cap").jsonPrimitive.int),
            )
        }
    }

    // ---------- data.json ----------

    private val data by lazy { load("data.json") }

    /** A JSON number, or null for JSON null. */
    private fun JsonElement.mbOrNull(): Double? = jsonPrimitive.doubleOrNull

    private fun rule(o: JsonObject): DataRule {
        val window = o["time_window"]?.jsonObject
        return DataRule(
            kind = DataRule.Kind.fromWire(o.str("kind")!!),
            app = o.str("app"),
            limitMb = o["limit_mb"]?.jsonPrimitive?.double,
            weekday = o["weekday"]?.jsonPrimitive?.int,
            onDate = o.str("on_date"),
            windowFrom = window?.str("from"),
            windowTo = window?.str("to"),
        )
    }

    @TestFactory
    fun decideData(): List<DynamicTest> {
        val rules = data.getValue("rules").jsonArray.map { rule(it.jsonObject) }
        return data.cases("cases").map { v ->
            dynamicTest("data: ${v.str("name")}") {
                val usage = v.getValue("usage").jsonObject
                val input = DataInput(
                    rules = rules,
                    app = v.str("app")!!,
                    date = v.str("date")!!,
                    time = v.str("time")!!,
                    strict = v["strict"]?.jsonPrimitive?.booleanOrNull ?: true,
                    dataOff = v["data_off"]?.jsonPrimitive?.booleanOrNull ?: false,
                    bonusTodayMb = v["bonus_today_mb"]?.jsonPrimitive?.double ?: 0.0,
                    todayByAppMb = usage["today_by_app_mb"]?.jsonObject?.mapValues { it.value.jsonPrimitive.double } ?: emptyMap(),
                    weekTotalMb = usage["week_total_mb"]?.mbOrNull(),
                    monthTotalMb = usage["month_total_mb"]?.mbOrNull(),
                )
                val expect = v.getValue("expect").jsonObject
                val d = DataLimits.decide(input)
                assertEquals(expect.str("decision"), d.decision.wire)
                assertEquals(expect.str("reason"), d.reason.wire)
                assertEquals(expect.getValue("remaining_mb").mbOrNull(), d.remainingMb)
            }
        }
    }
    // ---------- schedule.json ----------

    private val schedule by lazy { load("schedule.json") }

    /** The named rule_set row, read through the same tolerant parser the app uses. */
    private fun ruleSet(name: String) = Schedules.parse(schedule.getValue("rule_sets").jsonObject.getValue(name).toString())

    private fun localTime(s: String?) = s?.let { LocalDateTime.parse(it) }

    @TestFactory
    fun decideSchedule(): List<DynamicTest> = schedule.cases("decide").map { v ->
        dynamicTest("schedule: ${v.str("name")}") {
            val st = v.getValue("state").jsonObject
            val d = Schedules.decide(
                rules = ruleSet(v.str("rule_set")!!),
                app = v.str("app")!!,
                alwaysAllowed = v["always_allowed"]?.jsonPrimitive?.booleanOrNull ?: false,
                now = LocalDateTime.parse(v.str("now")!!),
                state = ScheduleState(
                    locked = st["locked"]?.jsonPrimitive?.booleanOrNull ?: false,
                    bedtimeUntil = localTime(st.str("bedtime_until")),
                    bonusMinutesToday = st["bonus_minutes_today"]?.jsonPrimitive?.int ?: 0,
                    funMinutesUsedToday = st["fun_minutes_used_today"]?.jsonPrimitive?.int ?: 0,
                ),
            )
            val expect = v.getValue("expect").jsonObject
            assertEquals(expect.str("decision"), d.decision.wire)
            assertEquals(expect.str("reason"), d.reason?.wire)
            assertEquals(expect.str("mode"), d.mode.wire)
            assertEquals(expect.getValue("fun_minutes_left").jsonPrimitive.intOrNull, d.funMinutesLeft)
            assertEquals(localTime(expect.str("mode_ends_at")), d.modeEndsAt)
        }
    }

    @TestFactory
    fun bedtimeUntil(): List<DynamicTest> = schedule.cases("bedtime_until").map { v ->
        dynamicTest("bedtime_until: ${v.str("name")}") {
            assertEquals(
                LocalDateTime.parse(v.str("expect")!!),
                Schedules.bedtimeUntil(ruleSet(v.str("rule_set")!!).slots, LocalDateTime.parse(v.str("now")!!)),
            )
        }
    }

    // ---------- commands.json ----------

    private val commands by lazy { load("commands.json") }
    private val commandKey by lazy {
        val h = commands.str("command_key_hex")!!
        ByteArray(h.length / 2) { i -> h.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
    }

    private fun command(o: JsonObject) = SignedCommand(
        id = o.str("id")!!,
        deviceId = o.str("device_id")!!,
        kind = o.str("kind")!!,
        payload = o.getValue("payload").jsonObject.mapValues { (_, e) ->
            val p = e.jsonPrimitive
            if (p.isString) p.content else p.booleanOrNull ?: p.longOrNull ?: p.double
        },
        signature = o.str("signature")!!,
    )

    @TestFactory
    fun signCommand(): List<DynamicTest> = commands.cases("sign").map { v ->
        dynamicTest("sign ${v.getValue("command").jsonObject.str("id")}") {
            val cmd = command(v.getValue("command").jsonObject)
            assertEquals(v.str("canonical_payload"), Commands.canonicalPayload(cmd.payload))
            assertEquals(v.str("signature"), Commands.sign(commandKey, cmd))
        }
    }

    @TestFactory
    fun verifyCommand(): List<DynamicTest> = commands.cases("verify").map { v ->
        dynamicTest("verify: ${v.str("why")}") {
            assertEquals(v.str("expect"), Commands.verify(commandKey, command(v.getValue("command").jsonObject), v.str("now")!!).wire)
        }
    }
}
