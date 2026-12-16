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

    @Test fun `reads sent_to, ignoring anything that is not a device id string`() {
        assertEquals(listOf("d1", "d2"), Requests.sentTo(detail("""{"sent_to":["d1",3,null,"d2"]}""")))
        assertEquals(emptyList<String>(), Requests.sentTo(detail("""{"sent_to":"d1"}""")))
        assertEquals(emptyList<String>(), Requests.sentTo(null))
    }
}
