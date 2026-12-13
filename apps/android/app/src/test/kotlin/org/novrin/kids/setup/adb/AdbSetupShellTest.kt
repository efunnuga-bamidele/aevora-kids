package org.novrin.kids.setup.adb

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPair
import java.security.KeyStore
import java.security.PublicKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedTrustManager
import kotlin.concurrent.thread

/**
 * A stand-in for adbd's Wireless debugging port on the JVM: CNXN, the STLS upgrade, TLS 1.3 that requires a client
 * certificate whose key is [trusted] (adbd's paired keys), then shell v2 streams answered from [answers].
 */
private class FakeAdbd(
    @Volatile var trusted: PublicKey?,
    private val answers: Map<String, Pair<String, Int>>,
) : AutoCloseable {
    private val server = ServerSocket(0, 10, InetAddress.getLoopbackAddress())
    val port: Int get() = server.localPort
    /** Every command that reached the shell, in order. */
    val commands = CopyOnWriteArrayList<String>()
    private val sockets = CopyOnWriteArrayList<Socket>()
    private val tls: SSLContext = run {
        val keys = rsaKeys()
        val password = "test".toCharArray()
        val store = KeyStore.getInstance("PKCS12").apply {
            load(null)
            setKeyEntry("adbd", keys.private, password, arrayOf(SelfSignedCert.create(keys)))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, password) }
        SSLContext.getInstance("TLSv1.3").apply { init(kmf.keyManagers, arrayOf(PairedKeysOnly()), null) }
    }

    init {
        thread(isDaemon = true, name = "fake-adbd") {
            while (!server.isClosed) {
                val s = try {
                    server.accept()
                } catch (e: IOException) {
                    break
                }
                sockets += s
                thread(isDaemon = true) { serve(s) }
            }
        }
    }

    private fun serve(sock: Socket) {
        try {
            val cnxn = AdbMessage.read(sock.getInputStream())
            check(cnxn.command == AdbMessage.CNXN)
            sock.getOutputStream().write(AdbMessage(AdbMessage.STLS, AdbMessage.STLS_VERSION, 0).encode())
            check(AdbMessage.read(sock.getInputStream()).command == AdbMessage.STLS)
            val secure = tls.socketFactory.createSocket(sock, sock.inetAddress.hostAddress, sock.port, true) as SSLSocket
            secure.useClientMode = false
            secure.needClientAuth = true
            secure.startHandshake()
            val input = secure.inputStream
            val out = secure.outputStream
            out.write(AdbMessage(AdbMessage.CNXN, AdbMessage.VERSION, AdbMessage.MAX_PAYLOAD, "device::features=shell_v2,cmd\u0000".toByteArray()).encode())
            var nextId = 100
            while (true) {
                val m = AdbMessage.read(input)
                if (m.command != AdbMessage.OPEN) continue
                val command = String(m.payload, Charsets.UTF_8).trimEnd('\u0000').removePrefix("shell,v2,raw:")
                commands += command
                val (text, exit) = answers[command] ?: ("/system/bin/sh: $command: not found\n" to 127)
                val remote = nextId++
                val body = v2(1, text.toByteArray()) + v2(3, byteArrayOf(exit.toByte()))
                out.write(AdbMessage(AdbMessage.OKAY, remote, m.arg0).encode())
                // Two writes split inside a shell packet header, as a real stream may arrive.
                out.write(AdbMessage(AdbMessage.WRTE, remote, m.arg0, body.copyOfRange(0, 3)).encode())
                out.write(AdbMessage(AdbMessage.WRTE, remote, m.arg0, body.copyOfRange(3, body.size)).encode())
                out.write(AdbMessage(AdbMessage.CLSE, remote, m.arg0).encode())
                out.flush()
            }
        } catch (e: Exception) {
            // The client hung up, or its certificate was refused.
        } finally {
            sock.close()
        }
    }

    /** Hangs up every open connection, as adbd does when Wireless debugging is switched off and on. */
    fun restart(): FakeAdbd = FakeAdbd(trusted, answers)

    override fun close() {
        server.close()
        sockets.forEach { runCatching { it.close() } }
    }

    private inner class PairedKeysOnly : X509ExtendedTrustManager() {
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String?) {
            if (chain.firstOrNull()?.publicKey != trusted) throw CertificateException("unknown key")
        }
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String?, socket: Socket?) = checkClientTrusted(chain, authType)
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String?, engine: SSLEngine?) = checkClientTrusted(chain, authType)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) { throw CertificateException("server only") }
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) { throw CertificateException("server only") }
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) { throw CertificateException("server only") }
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}

private class MemoryKeys(var pair: KeyPair? = null) : AdbKeys {
    var deleted = false
    override fun load() = pair
    override fun loadOrCreate() = pair ?: rsaKeys().also { pair = it }
    override fun delete() { deleted = true; pair = null }
}

private class FixedPorts(var pairing: Int? = null, var connect: Int? = null) : AdbDiscovery {
    var asked = 0
    override suspend fun pairingPort(): Int? { asked++; return pairing }
    override suspend fun connectPort(): Int? { asked++; return connect }
}

private object NoBinding : PairingBinding {
    override fun exportKeyingMaterial(socket: SSLSocket, label: String, length: Int): ByteArray = error("not in this test")
    override fun spake2(): Spake2 = error("not in this test")
}

class AdbSetupShellTest {
    private val keys = MemoryKeys(rsaKeys())
    private val answers = mapOf(
        SetupCommands.DUMPSYS_ACCOUNT to ("User UserInfo{0:Owner:c13} :\n  Accounts: 1\n    Account {name=mum@gmail.com, type=com.google}\n" to 0),
        SetupCommands.LIST_USERS to ("Users:\n\tUserInfo{0:Owner:c13} running\n" to 0),
        SetupCommands.GET_ADB_WIFI to ("1\n" to 0),
        SetupCommands.SET_DEVICE_OWNER to (
            "java.lang.IllegalStateException: Not allowed to set the device owner because there are already some accounts on the device\n" to 255
            ),
    )
    private var adbd = FakeAdbd(keys.pair!!.public, answers)
    private val ports = FixedPorts(connect = adbd.port)
    private val shell = AdbSetupShell(keys, ports, NoBinding, timeoutMs = 5_000)

    @AfterEach
    fun tearDown() {
        runBlocking { shell.forget() }
        adbd.close()
    }

    @Test
    fun `connects over TLS with the paired key and runs the setup commands`() = runBlocking {
        assertEquals(ShellResult.NotConnected, shell.run(SetupCommands.LIST_USERS))
        assertEquals(ConnectResult.Ok, shell.connect())

        assertEquals(ShellResult.Output("Users:\n\tUserInfo{0:Owner:c13} running\n", 0), shell.run(SetupCommands.LIST_USERS))
        assertEquals(listOf(AccountEntry("com.google", "mum@gmail.com")), shell.listAccounts())
        assertEquals(1, shell.userCount())
        assertTrue(shell.wirelessDebuggingEnabled())
        // The exit code comes through the shell v2 exit packet.
        assertEquals(255, (shell.run(SetupCommands.SET_DEVICE_OWNER) as ShellResult.Output).exitCode)
        assertEquals(DeviceOwnerResult.AccountsPresent, shell.setDeviceOwner())
    }

    @Test
    fun `refuses every command outside the allowlist without sending it`() = runBlocking {
        assertEquals(ConnectResult.Ok, shell.connect())
        for (bad in listOf("reboot", "pm uninstall org.novrin.kids", "${SetupCommands.LIST_USERS}; reboot", " ${SetupCommands.LIST_USERS}", "")) {
            assertEquals(ShellResult.Refused, shell.run(bad), bad)
        }
        assertTrue(shell.run(SetupCommands.LIST_USERS) is ShellResult.Output)
        assertEquals(listOf(SetupCommands.LIST_USERS), adbd.commands.toList())
    }

    @Test
    fun `a key adbd does not know reads as not paired`() = runBlocking {
        adbd.trusted = rsaKeys().public
        assertEquals(ConnectResult.NotPaired, shell.connect())
        assertEquals(ShellResult.NotConnected, shell.run(SetupCommands.LIST_USERS))
        assertTrue(adbd.commands.isEmpty())
    }

    @Test
    fun `no stored key reads as not paired without asking the network`() = runBlocking {
        keys.pair = null
        assertEquals(ConnectResult.NotPaired, shell.connect())
        assertEquals(0, ports.asked)
        assertNull(keys.pair) // connecting never creates a key; only pairing does
    }

    @Test
    fun `no connect service, or a closed port, reads as not found`() = runBlocking {
        ports.connect = null
        assertEquals(ConnectResult.NotFound, shell.connect())
        ports.connect = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        assertEquals(ConnectResult.NotFound, shell.connect())
    }

    @Test
    fun `a connection adbd dropped is replaced on the next connect`() = runBlocking {
        assertEquals(ConnectResult.Ok, shell.connect())
        adbd.close()
        val second = adbd.restart()
        adbd = second
        ports.connect = second.port
        // The old socket may still look open; connect probes it and opens a new one.
        assertEquals(ConnectResult.Ok, shell.connect())
        assertTrue(shell.run(SetupCommands.LIST_USERS) is ShellResult.Output)
        assertEquals(listOf(SetupCommands.LIST_USERS), second.commands.filter { it != SetupCommands.GET_ADB_WIFI })
    }

    @Test
    fun `forget closes the connection and deletes the key`() = runBlocking {
        assertEquals(ConnectResult.Ok, shell.connect())
        shell.forget()
        assertTrue(keys.deleted)
        assertNull(keys.pair)
        assertEquals(ShellResult.NotConnected, shell.run(SetupCommands.LIST_USERS))
        assertEquals(ConnectResult.NotPaired, shell.connect())
    }

    @Test
    fun `pairing needs six digits and an open pairing dialog`() = runBlocking {
        for (bad in listOf("12345", "1234567", "12a456", "")) {
            assertEquals(PairResult.WrongCode, shell.pair(bad))
        }
        assertEquals(0, ports.asked)
        assertEquals(PairResult.NotFound, shell.pair("123456"))
        assertEquals(1, ports.asked)
        assertFalse(adbd.commands.isNotEmpty())
    }
}
