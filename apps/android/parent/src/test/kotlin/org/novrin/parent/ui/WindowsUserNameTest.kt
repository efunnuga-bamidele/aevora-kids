package org.novrin.parent.ui

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class WindowsUserNameTest {
    private val vectors = File(System.getProperty("novrin.testVectorsDir") ?: error("novrin.testVectorsDir not set"))

    @Test fun `every case of the shared windows-user-name vectors gives the website's name`() {
        val cases = Json.parseToJsonElement(File(vectors, "windows-user-name.json").readText()).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 8)
        for (case in cases) {
            val c = case.jsonObject
            val name = c.getValue("name").jsonPrimitive.content
            assertEquals(c.getValue("expected").jsonPrimitive.content, windowsUserName(name), "name \"$name\"")
        }
    }

    @Test fun `a missing name gives child`() = assertEquals("child", windowsUserName(null))
}
