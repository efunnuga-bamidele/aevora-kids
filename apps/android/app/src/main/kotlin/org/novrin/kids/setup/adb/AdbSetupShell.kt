package org.novrin.kids.setup.adb

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyPair
import java.security.interfaces.RSAPublicKey
import javax.net.ssl.SSLSocket

/** This app's adb key pair, kept in app-private storage. */
internal interface AdbKeys {
    /** The stored key pair, or null before the first pairing. */
    fun load(): KeyPair?
    fun loadOrCreate(): KeyPair
    fun delete()
}

/** Finds this phone's own Wireless debugging services; the port, or null when the service is not advertised. */
internal interface AdbDiscovery {
    suspend fun pairingPort(): Int?
    suspend fun connectPort(): Int?
}

/** The two platform pieces pairing needs: RFC 5705 keying material from the TLS session, and SPAKE2. */
internal interface PairingBinding {
    fun exportKeyingMaterial(socket: SSLSocket, label: String, length: Int): ByteArray
    fun spake2(): Spake2
}

/**
 * The [SetupShell] itself, free of Android types so it runs on the JVM in tests: pairs and connects to adbd on
 * [host] (always this phone's loopback address), and runs one allowed command at a time over a single connection.
 */
internal class AdbSetupShell(
    private val keys: AdbKeys,
    private val discovery: AdbDiscovery,
    private val binding: PairingBinding,
    private val host: String = LOOPBACK,
    private val timeoutMs: Int = TIMEOUT_MS,
) : SetupShell {
    private val mutex = Mutex()
    private val lock = Any()
    private var connection: AdbConnection? = null

    override suspend fun pair(code: String, port: Int?): PairResult {
        if (!PAIR_CODE.matches(code)) return PairResult.WrongCode
        return mutex.withLock {
            val p = port ?: discovery.pairingPort() ?: return@withLock PairResult.NotFound
            withContext(Dispatchers.IO) { pairAt(p, code) }
        }
    }

    private fun pairAt(port: Int, code: String): PairResult = try {
        val kp = keys.loadOrCreate()
        val tls = AdbTls.context(kp, SelfSignedCert.create(kp))
        val plain = Socket()
        plain.use {
            plain.connect(InetSocketAddress(host, port), timeoutMs)
            plain.soTimeout = timeoutMs
            (tls.socketFactory.createSocket(plain, host, port, true) as SSLSocket).use { secure ->
                secure.startHandshake()
                val exported = binding.exportKeyingMaterial(secure, AdbPairing.EXPORT_LABEL, AdbPairing.EXPORT_LENGTH)
                val peerInfo = AndroidPubkey.withName(kp.public as RSAPublicKey, PEER_NAME)
                AdbPairing.pair(secure, exported, code, binding.spake2(), peerInfo)
            }
        }
        PairResult.Ok
    } catch (e: AdbPairing.WrongCodeException) {
        PairResult.WrongCode
    } catch (e: ConnectException) {
        // The pairing dialog was closed: its port no longer listens.
        PairResult.NotFound
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        PairResult.Failed(problem(e))
    }

    override suspend fun connect(): ConnectResult = mutex.withLock {
        withContext(Dispatchers.IO) {
            current()?.let { c ->
                // A connection from an earlier refresh: keep it only if adbd still answers on it.
                try {
                    c.shell(SetupCommands.GET_ADB_WIFI)
                    return@withContext ConnectResult.Ok
                } catch (e: IOException) {
                    drop(c)
                }
            }
            val kp = keys.load() ?: return@withContext ConnectResult.NotPaired
            val port = discovery.connectPort() ?: return@withContext ConnectResult.NotFound
            try {
                val plain = Socket()
                try {
                    plain.connect(InetSocketAddress(host, port), timeoutMs)
                    val c = AdbConnection.open(plain, AdbTls.context(kp, SelfSignedCert.create(kp)), timeoutMs)
                    synchronized(lock) { connection = c }
                    ConnectResult.Ok
                } catch (e: Exception) {
                    plain.close()
                    throw e
                }
            } catch (e: NotPairedException) {
                ConnectResult.NotPaired
            } catch (e: ConnectException) {
                ConnectResult.NotFound
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ConnectResult.Failed(problem(e))
            }
        }
    }

    override suspend fun run(command: String): ShellResult {
        // Checked here, inside the implementation, so no caller can widen what the setup may do.
        if (command !in SetupCommands.ALLOWED) return ShellResult.Refused
        return mutex.withLock {
            val c = current() ?: return@withLock ShellResult.NotConnected
            withContext(Dispatchers.IO) {
                try {
                    c.shell(command)
                } catch (e: IOException) {
                    drop(c)
                    ShellResult.Failed(problem(e))
                }
            }
        }
    }

    // Under the lock, so a pairing or connection still in flight cannot write a key after it is deleted.
    override suspend fun forget() = mutex.withLock {
        synchronized(lock) {
            connection?.let { runCatching { it.close() } }
            connection = null
        }
        keys.delete()
    }

    private fun current(): AdbConnection? = synchronized(lock) { connection }

    private fun drop(c: AdbConnection) {
        runCatching { c.close() }
        synchronized(lock) { if (connection === c) connection = null }
    }

    companion object {
        const val LOOPBACK = "127.0.0.1"
        const val TIMEOUT_MS = 20_000
        /** How this app appears in Settings' list of paired devices. */
        const val PEER_NAME = "Novrin Kids setup"
        private val PAIR_CODE = Regex("[0-9]{6}")

        /** The kind of failure only: messages from the network stack are not shown, and codes or keys never are. */
        private fun problem(e: Exception): String = e::class.java.simpleName.ifEmpty { "error" }
    }
}
