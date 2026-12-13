package org.novrin.kids.setup.adb

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertThrows
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AdbWireTest {
    @Test
    fun `a message survives encode and read, with adb's header layout`() {
        val payload = "shell,v2,raw:pm list users".toByteArray() + 0.toByte()
        val bytes = AdbMessage(AdbMessage.OPEN, 7, 0, payload).encode()
        assertEquals(AdbMessage.HEADER + payload.size, bytes.size)

        val h = ByteBuffer.wrap(bytes, 0, AdbMessage.HEADER).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x4e45504f, h.int) // "OPEN" in little-endian
        assertEquals(7, h.int)
        assertEquals(0, h.int)
        assertEquals(payload.size, h.int)
        assertEquals(payload.sumOf { it.toInt() and 0xFF }, h.int)
        assertEquals(AdbMessage.OPEN.inv(), h.int)
        assertEquals("OPEN", String(bytes, 0, 4, Charsets.US_ASCII))

        val back = AdbMessage.read(ByteArrayInputStream(bytes))
        assertEquals(AdbMessage.OPEN, back.command)
        assertEquals(7, back.arg0)
        assertEquals(0, back.arg1)
        assertArrayEquals(payload, back.payload)
    }

    @Test
    fun `messages are read one after another from a stream without reading past them`() {
        val stream = ByteArrayOutputStream().apply {
            write(AdbMessage(AdbMessage.STLS, AdbMessage.STLS_VERSION, 0).encode())
            write(AdbMessage(AdbMessage.WRTE, 3, 9, byteArrayOf(1, 2, 3)).encode())
            write(0x16) // the first byte of a TLS record must stay unread
        }.toByteArray()
        val input = ByteArrayInputStream(stream)
        val stls = AdbMessage.read(input)
        assertEquals(AdbMessage.STLS, stls.command)
        assertEquals(AdbMessage.STLS_VERSION, stls.arg0)
        assertEquals(0, stls.payload.size)
        val wrte = AdbMessage.read(input)
        assertEquals(listOf(3, 9), listOf(wrte.arg0, wrte.arg1))
        assertArrayEquals(byteArrayOf(1, 2, 3), wrte.payload)
        assertEquals(0x16, input.read())
    }

    @Test
    fun `a bad magic or an oversized payload is rejected`() {
        val bytes = AdbMessage(AdbMessage.CNXN, 1, 2, byteArrayOf(9)).encode()
        val badMagic = bytes.copyOf().also { it[20] = (it[20] + 1).toByte() }
        assertThrows(IOException::class.java) { AdbMessage.read(ByteArrayInputStream(badMagic)) }

        val huge = ByteBuffer.allocate(AdbMessage.HEADER).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(AdbMessage.WRTE).putInt(0).putInt(0).putInt(AdbMessage.MAX_PAYLOAD + 1).putInt(0).putInt(AdbMessage.WRTE.inv())
            .array()
        assertThrows(IOException::class.java) { AdbMessage.read(ByteArrayInputStream(huge)) }
        assertThrows(IOException::class.java) { AdbMessage.read(ByteArrayInputStream(bytes.copyOf(10))) }
    }

    @Test
    fun `the shell v2 decoder joins packets split anywhere across chunks`() {
        val stream = v2(1, "Users:\n".toByteArray()) + v2(2, "warn ".toByteArray()) +
            v2(1, "\tUserInfo{0:Owner:c13} running\n".toByteArray()) + v2(3, byteArrayOf(255.toByte()))
        // Every split point, including inside the 5-byte packet headers.
        for (cut in 1 until stream.size) {
            val d = ShellV2Decoder()
            d.feed(stream.copyOfRange(0, cut))
            d.feed(stream.copyOfRange(cut, stream.size))
            assertEquals("Users:\nwarn \tUserInfo{0:Owner:c13} running\n", d.output(), "cut at $cut")
            assertEquals(255, d.exitCode, "cut at $cut")
        }
        val bytewise = ShellV2Decoder()
        for (b in stream) {
            bytewise.feed(byteArrayOf(b))
        }
        assertEquals(255, bytewise.exitCode)
        assertEquals("Users:\nwarn \tUserInfo{0:Owner:c13} running\n", bytewise.output())
    }

    @Test
    fun `no exit packet means no exit code yet, and an empty exit packet means 0`() {
        val d = ShellV2Decoder()
        d.feed(v2(1, "partial".toByteArray()))
        assertNull(d.exitCode)
        d.feed(v2(3, ByteArray(0)))
        assertEquals(0, d.exitCode)
    }

    @Test
    fun `a shell packet with a negative or huge length is an IOException, not a crash`() {
        for (len in listOf(-1, Int.MIN_VALUE, AdbMessage.MAX_PAYLOAD + 1)) {
            val packet = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN).put(1).putInt(len).array()
            assertThrows(IOException::class.java) { ShellV2Decoder().feed(packet + ByteArray(8)) }
        }
    }
}

/** One shell protocol v2 packet: [id:1][length:4 LE][data]. */
internal fun v2(id: Int, data: ByteArray): ByteArray =
    ByteBuffer.allocate(5 + data.size).order(ByteOrder.LITTLE_ENDIAN).put(id.toByte()).putInt(data.size).put(data).array()
