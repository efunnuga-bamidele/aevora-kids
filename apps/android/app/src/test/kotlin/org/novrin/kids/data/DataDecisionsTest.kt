package org.novrin.kids.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.novrin.kids.rules.DataDecision
import org.novrin.kids.rules.DataRule
import org.novrin.kids.store.Settings
import org.novrin.kids.testing.MemoryStore
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime

class DataDecisionsTest {

    private val data: JsonObject by lazy {
        val dir = System.getProperty("novrin.testVectorsDir") ?: error("system property novrin.testVectorsDir is not set")
        val file = File(dir, "data.json")
        check(file.isFile) { "test vector file not found: ${file.absolutePath}" }
        Json.parseToJsonElement(file.readText()).jsonObject
    }

    private fun JsonObject.str(key: String): String? = get(key)?.takeUnless { it is JsonNull }?.jsonPrimitive?.content

    /**
     * Every shared/test-vectors/data.json case through the phone's path: the rules as cached JSON, the state as the DATA
     * commands set it, usage in bytes, the moment as Lagos time, and `novrin` as this app's package.
     */
    @TestFactory
    fun `shared data vectors`(): List<DynamicTest> {
        val rulesJson = data.getValue("rules").jsonArray.toString()
        val cases = data.getValue("cases").jsonArray.map { it.jsonObject }
        check(cases.isNotEmpty())
        return cases.map { v ->
            dynamicTest("data: ${v.str("name")}") {
                val settings = Settings(MemoryStore())
                settings.cacheRules("data_rule", rulesJson)
                val date = LocalDate.parse(v.str("date")!!)
                if (v["data_off"]?.jsonPrimitive?.booleanOrNull == true) settings.dataOff = true
                v["bonus_today_mb"]?.jsonPrimitive?.double?.let { settings.addDataBonus(date, it.toLong()) }
                val usage = v.getValue("usage").jsonObject
                fun bytes(mb: Double) = (mb * 1_000_000).toLong()
                val app = v.str("app")!!.let { if (it == "novrin") DataDecisions.OWN_PACKAGE else it }
                val now = LocalDateTime.parse("${date}T${v.str("time")}").atZone(DataDecisions.LAGOS).toInstant().toEpochMilli()

                val d = DataDecisions(settings, strict = v["strict"]?.jsonPrimitive?.booleanOrNull ?: true).decide(
                    app,
                    usage["today_by_app_mb"]?.jsonObject?.mapValues { bytes(it.value.jsonPrimitive.double) } ?: emptyMap(),
                    usage["week_total_mb"]?.jsonPrimitive?.doubleOrNull?.let(::bytes) ?: 0L,
                    usage["month_total_mb"]?.jsonPrimitive?.doubleOrNull?.let(::bytes) ?: 0L,
                    now,
                )
                val expect = v.getValue("expect").jsonObject
                assertEquals(expect.str("decision"), d.decision.wire)
                assertEquals(expect.str("reason"), d.reason.wire)
                assertEquals(expect.getValue("remaining_mb").jsonPrimitive.doubleOrNull, d.remainingMb)
            }
        }
    }

    @Test
    fun `absent or malformed cached rules give no rules, so strict mode is off`() {
        for (json in listOf(null, "", "not json", "{}", "[1,2]", """{"kind":"daily"}""")) {
            assertEquals(emptyList<DataRule>(), DataDecisions.parseRules(json), json.toString())
        }
        val settings = Settings(MemoryStore()).apply { cacheRules("data_rule", "not json") }
        val blocked = DataDecisions(settings).blockedApps(listOf("com.whatsapp", DataDecisions.OWN_PACKAGE), emptyMap(), 0L, 0L, 0L)
        assertEquals(emptySet<String>(), blocked.keys)
    }

    @Test
    fun `strict mode is on only when the child has a strict_allow rule, and DATA OFF blocks either way`() {
        val apps = listOf("com.game", "com.whatsapp", DataDecisions.OWN_PACKAGE)
        val settings = Settings(MemoryStore()).apply { cacheRules("data_rule", """[{"kind":"daily","limit_mb":50}]""") }
        fun blocked() = DataDecisions(settings).blockedApps(apps, emptyMap(), 0L, 0L, 0L)

        assertEquals(emptyMap<String, DataDecision.Reason>(), blocked())

        settings.cacheRules("data_rule", """[{"kind":"daily","limit_mb":50},{"kind":"strict_allow","app":"com.whatsapp"}]""")
        assertEquals(mapOf("com.game" to DataDecision.Reason.STRICT_NOT_ALLOWED), blocked())

        // A Wi-Fi strict_allow row is left out, so it does not turn strict mode on.
        settings.cacheRules("data_rule", """[{"kind":"strict_allow","app":"com.whatsapp","network":"wifi"}]""")
        assertEquals(emptyMap<String, DataDecision.Reason>(), blocked())

        settings.cacheRules("data_rule", "[]")
        settings.dataOff = true
        assertEquals(setOf("com.game", "com.whatsapp"), blocked().keys)
    }

    @Test
    fun `Wi-Fi and unknown rows are left out, a missing limit is 0, a window without both times is ignored`() {
        val rules = DataDecisions.parseRules(
            """[{"kind":"daily","network":"wifi","limit_mb":5},{"kind":"hourly","limit_mb":5},
               {"kind":"monthly","network":"mobile","limit_mb":null},{"kind":"window","time_window":{"from":"16:00"}},
               {"kind":"strict_allow","app":"com.whatsapp"}]""",
        )
        assertEquals(
            listOf(DataRule(DataRule.Kind.MONTHLY, limitMb = 0.0), DataRule(DataRule.Kind.STRICT_ALLOW, app = "com.whatsapp")),
            rules,
        )
    }

    @Test
    fun `this app's own usage is never counted`() {
        val settings = Settings(MemoryStore()).apply {
            cacheRules("data_rule", """[{"kind":"strict_allow","app":"com.whatsapp"},{"kind":"daily","limit_mb":10}]""")
        }
        val usage = mapOf(DataDecisions.OWN_PACKAGE to 500_000_000L, "com.whatsapp" to 4_000_000L)
        assertEquals(6.0, DataDecisions(settings).decide("com.whatsapp", usage, 0L, 0L, 0L).remainingMb)
    }

    @Test
    fun `the bonus belongs to one date, and a new date starts again`() {
        val settings = Settings(MemoryStore())
        val today = LocalDate.parse("2027-03-10")
        settings.addDataBonus(today, 50)
        settings.addDataBonus(today, 20)
        assertEquals(70L, settings.dataBonusMb(today))
        assertEquals(0L, settings.dataBonusMb(today.plusDays(1)))
        settings.addDataBonus(today.plusDays(1), 10)
        assertEquals(10L, settings.dataBonusMb(today.plusDays(1)))
        assertEquals(0L, settings.dataBonusMb(today))
    }

    @Test
    fun `forgetting the enrolment clears data off and the bonus`() {
        val settings = Settings(MemoryStore())
        settings.dataOff = true
        settings.addDataBonus(LocalDate.parse("2027-03-10"), 50)
        settings.forgetEnrolment()
        assertEquals(false, settings.dataOff)
        assertEquals(0L, settings.dataBonusMb(LocalDate.parse("2027-03-10")))
    }
}
