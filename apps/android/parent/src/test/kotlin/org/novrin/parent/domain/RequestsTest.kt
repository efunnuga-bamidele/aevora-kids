package org.novrin.parent.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RequestsTest {
    private fun detail(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test fun `the devices an approval already reached are never shown and do not change the command`() {
        val d = detail("""{"minutes":20,"reason":"Finished my maths","sent_to":["dev-a1","dev-b2"]}""")
        assertEquals("20 minutes · “Finished my maths”", Requests.describeDetail("more_time", d))
        assertEquals(Requests.approvalCommand("more_time", detail("""{"minutes":20}""")), Requests.approvalCommand("more_time", d))
        assertEquals("", Requests.describeDetail("skip_topic", detail("""{"sent_to":["dev-a1"]}""")))
    }

    @Test fun `approving install_app gives approve_install for 60 minutes with the app's name and a valid package`() {
        assertEquals(
            Requests.Command("approve_install", mapOf("app_name" to "Duolingo", "minutes" to "60", "package" to "com.duolingo")),
            Requests.approvalCommand("install_app", detail("""{"app_name":" Duolingo ","package":"com.duolingo","reason":"French"}""")),
        )
        assertEquals("Duolingo · “French”", Requests.describeDetail("install_app", detail("""{"app_name":"Duolingo","reason":"French"}""")))
    }

    @Test fun `the app name is cleaned like the website's appName`() {
        assertEquals("Duo lingo", Requests.appName(detail("""{"app_name":"Duo\nlingo\u007f"}""")))
        assertEquals("a".repeat(100), Requests.appName(detail("""{"app_name":"${"a".repeat(150)}"}""")))
        assertEquals("a".repeat(99), Requests.appName(detail("""{"app_name":"${"a".repeat(99)}\uD83D\uDE00"}""")))
        assertEquals(null, Requests.appName(detail("""{"app_name":"  "}""")))
        assertEquals(null, Requests.appName(detail("""{"app_name":7}""")))
        assertEquals("Duo lingo", (Requests.approvalCommand("install_app", detail("""{"app_name":"Duo\nlingo"}"""))?.input?.get("app_name")))
        assertEquals("a".repeat(100), Requests.approvalCommand("install_app", detail("""{"app_name":"${"a".repeat(101)}"}"""))?.input?.get("app_name"))
    }

    @Test fun `approve_install drops a bad package and sends nothing without a name the phone accepts`() {
        assertEquals(
            Requests.Command("approve_install", mapOf("app_name" to "Duolingo", "minutes" to "60")),
            Requests.approvalCommand("install_app", detail("""{"app_name":"Duolingo","package":"duolingo; rm"}""")),
        )
        assertEquals(null, Requests.approvalCommand("install_app", detail("""{"package":"com.duolingo"}""")))
        assertEquals(null, Requests.approvalCommand("install_app", detail("""{"app_name":" \n "}""")))
        assertEquals(null, Requests.approvalCommand("skip_topic", detail("""{"topic":"Fractions"}""")))
    }

    @Test fun `reads sent_to, ignoring anything that is not a device id string`() {
        assertEquals(listOf("d1", "d2"), Requests.sentTo(detail("""{"sent_to":["d1",3,null,"d2"]}""")))
        assertEquals(emptyList<String>(), Requests.sentTo(detail("""{"sent_to":"d1"}""")))
        assertEquals(emptyList<String>(), Requests.sentTo(null))
    }
}
