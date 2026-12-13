package org.novrin.kids.setup.adb

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/** One ADB transport packet (AOSP packages/modules/adb/protocol.txt): a 24-byte little-endian header and a payload. */
internal class AdbMessage(val command: Int, val arg0: Int, val arg1: Int, val payload: ByteArray = ByteArray(0)) {
    fun encode(): ByteArray {
        val checksum = payload.sumOf { it.toInt() and 0xFF }
        return ByteBuffer.allocate(HEADER + payload.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(command).putInt(arg0).putInt(arg1).putInt(payload.size).putInt(checksum).putInt(command.inv())
            .put(payload).array()
    }

    companion object {
        const val HEADER = 24
        const val CNXN = 0x4e584e43
        const val STLS = 0x534c5453
        const val AUTH = 0x48545541
        const val OPEN = 0x4e45504f
        const val OKAY = 0x59414b4f
        const val CLSE = 0x45534c43
        const val WRTE = 0x45545257
        const val VERSION = 0x01000001 // skips payload checksums, as every adbd since Android 9 does
        const val STLS_VERSION = 0x01000000
        const val MAX_PAYLOAD = 1024 * 1024

        fun read(input: InputStream): AdbMessage {
            val data = DataInputStream(input)
            val header = ByteArray(HEADER).also { data.readFully(it) }
            val b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val command = b.int
            val arg0 = b.int
            val arg1 = b.int
            val length = b.int
            b.int // checksum: not checked, as with VERSION
            if (b.int != command.inv()) throw IOException("bad adb packet magic")
            if (length < 0 || length > MAX_PAYLOAD) throw IOException("bad adb payload length $length")
            return AdbMessage(command, arg0, arg1, ByteArray(length).also { data.readFully(it) })
        }
    }
}

/**
 * A single-stream ADB client for adbd's Wireless debugging port: CNXN, then the STLS upgrade to TLS where
 * adbd checks our client certificate's key against its paired keys, then one `shell,v2` stream per command.
 * Commands run one at a time; callers serialise access.
 */
internal class AdbConnection private constructor(private val socket: Socket) : AutoCloseable {
    private val input = socket.getInputStream()
    private val output = socket.getOutputStream()
    private var nextLocalId = 1

    /** Runs [command] and returns its stdout and stderr (interleaved as received) and exit code. */
    fun shell(command: String): ShellResult.Output {
        val localId = nextLocalId++
        send(AdbMessage(AdbMessage.OPEN, localId, 0, "shell,v2,raw:$command".toByteArray() + 0.toByte()))
        val decoder = ShellV2Decoder()
        var remoteId = 0
        while (true) {
            val msg = AdbMessage.read(input)
            if (msg.arg1 != localId && msg.command != AdbMessage.CLSE) continue
            when (msg.command) {
                AdbMessage.OKAY -> remoteId = msg.arg0
                AdbMessage.WRTE -> {
                    remoteId = msg.arg0
                    decoder.feed(msg.payload)
                    send(AdbMessage(AdbMessage.OKAY, localId, remoteId))
                }
                AdbMessage.CLSE -> {
                    if (msg.arg1 != localId) continue
                    if (remoteId != 0) send(AdbMessage(AdbMessage.CLSE, localId, remoteId))
                    val exit = decoder.exitCode ?: throw IOException("shell closed without an exit code")
                    return ShellResult.Output(decoder.output(), exit)
                }
            }
        }
    }

    private fun send(msg: AdbMessage) {
        output.write(msg.encode())
        output.flush()
    }

    override fun close() = socket.close()

    companion object {
        private val BANNER = "host::features=shell_v2,cmd".toByteArray() + 0.toByte()

        /**
         * Opens the connection over [plain] (already connected). Throws [NotPairedException] when adbd rejects
         * our certificate, which is how an unpaired key shows up.
         */
        fun open(plain: Socket, tls: SSLContext, timeoutMs: Int = 20_000): AdbConnection {
            plain.soTimeout = timeoutMs
            plain.tcpNoDelay = true
            val out: OutputStream = plain.getOutputStream()
            out.write(AdbMessage(AdbMessage.CNXN, AdbMessage.VERSION, AdbMessage.MAX_PAYLOAD, BANNER).encode())
            out.flush()
            val first = AdbMessage.read(plain.getInputStream())
            if (first.command != AdbMessage.STLS) {
                plain.close()
                // AUTH means adbd wants the old RSA handshake: this is not the Wireless debugging port.
                throw IOException("adbd answered ${first.command.toString(16)} instead of STLS")
            }
            out.write(AdbMessage(AdbMessage.STLS, AdbMessage.STLS_VERSION, 0).encode())
            out.flush()
            val secure = tls.socketFactory.createSocket(plain, "127.0.0.1", plain.port, true) as SSLSocket
            secure.soTimeout = timeoutMs
            try {
                secure.startHandshake()
                // TLS 1.3 reports a rejected client certificate only on the first read.
                val reply = AdbMessage.read(secure.inputStream)
                if (reply.command != AdbMessage.CNXN) throw IOException("adbd sent ${reply.command.toString(16)} after TLS")
            } catch (e: IOException) {
                secure.close()
                if (e is javax.net.ssl.SSLException || e is EOFException || e is java.net.SocketException) {
                    throw NotPairedException(e)
                }
                throw e
            }
            return AdbConnection(secure)
        }
    }
}

internal class NotPairedException(cause: Throwable) : IOException("adbd rejected this app's key", cause)

/** Decodes the shell protocol v2 stream: packets of [id:1][length:4 LE][data]. */
internal class ShellV2Decoder {
    private val pending = ByteArrayOutputStream()
    private val out = ByteArrayOutputStream()
    var exitCode: Int? = null
        private set

    fun feed(bytes: ByteArray) {
        pending.write(bytes)
        val buf = pending.toByteArray()
        var pos = 0
        while (buf.size - pos >= 5) {
            val id = buf[pos].toInt()
            val len = ByteBuffer.wrap(buf, pos + 1, 4).order(ByteOrder.LITTLE_ENDIAN).int
            // A length adbd never sends: refused like a bad adb packet, never handed to the buffers below.
            if (len < 0 || len > AdbMessage.MAX_PAYLOAD) throw IOException("bad shell packet length $len")
            if (buf.size - pos - 5 < len) break
            val start = pos + 5
            when (id) {
                ID_STDOUT, ID_STDERR -> out.write(buf, start, len)
                ID_EXIT -> exitCode = if (len > 0) buf[start].toInt() and 0xFF else 0
            }
            pos = start + len
        }
        pending.reset()
        pending.write(buf, pos, buf.size - pos)
    }

    fun output(): String = out.toString(Charsets.UTF_8.name())

    private companion object {
        const val ID_STDOUT = 1
        const val ID_STDERR = 2
        const val ID_EXIT = 3
    }
}
