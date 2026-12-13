package org.novrin.kids.policy

import android.net.Network
import org.novrin.kids.store.Settings
import org.novrin.kids.sync.Clock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/** The two lookups that tell a broken Private DNS from no internet at all. Both block: call them off the main thread. */
interface DnsProbe {
    /** Resolves [host] the way apps do, through the phone's Private DNS. */
    fun systemResolves(host: String): Boolean

    /** Resolves [host] with a plain DNS query over UDP port 53 to a public resolver, bypassing Private DNS. */
    fun plainDnsResolves(host: String): Boolean
}

/**
 * The way back from strict Private DNS (safe browsing). If CleanBrowsing cannot be reached over DNS-over-TLS (an outage,
 * port 853 blocked), every lookup on the phone fails, Novrin's sync included, and the child cannot change the setting.
 * After [BROKEN_IN_A_ROW] offline syncs in a row where the phone's own lookup fails but a plain DNS query answers (so the
 * network works and only Private DNS does not), safe browsing is suspended for [SUSPEND_MS]: Private DNS back to
 * automatic, the setting unlocked. [DeviceControlsApplier] keeps it off until then, or until the parent's controls change.
 * A phone with no data at all fails both lookups and is left alone.
 */
class SafeBrowsingWatch(
    private val dpm: DevicePolicyGateway,
    private val settings: Settings,
    private val clock: Clock,
    private val log: (String) -> Unit = PolicyLog::info,
) {
    enum class Verdict { NOT_OURS, DNS_WORKS, NO_INTERNET, BROKEN, SUSPENDED }

    /** A sync failed to reach [backendHost] while a network was connected. Runs [probe] only while Novrin's host is set. */
    fun syncOffline(backendHost: String, probe: DnsProbe): Verdict {
        if (!dpm.isDeviceOwner || settings.released || dpm.privateDnsHost() != DeviceControls.SAFE_DNS_HOST) return reset(Verdict.NOT_OURS)
        if (probe.systemResolves(backendHost)) return reset(Verdict.DNS_WORKS)
        if (!probe.plainDnsResolves(backendHost)) return reset(Verdict.NO_INTERNET)
        val broken = settings.privateDnsBrokenCount + 1
        if (broken < BROKEN_IN_A_ROW) {
            settings.privateDnsBrokenCount = broken
            log("Private DNS looks unreachable ($broken of $BROKEN_IN_A_ROW)")
            return Verdict.BROKEN
        }
        settings.safeBrowsingSuspendedUntil = clock.nowMillis() + SUSPEND_MS
        settings.safeBrowsingSuspendedDigest = DeviceControls.digest(settings.cachedRules("rule_set"))
        settings.privateDnsBrokenCount = 0
        settings.safeBrowsingActive = false
        // Recorded first, so a re-apply in between keeps it off; then the setting is unlocked and the host taken back.
        dpm.clearUserRestriction(DeviceControlsApplier.PRIVATE_DNS_RESTRICTION)
        val result = dpm.setPrivateDnsHost(null)
        log("safe browsing suspended for 24 h: Private DNS unreachable while plain DNS works (automatic mode: result $result)")
        return Verdict.SUSPENDED
    }

    /** A sync reached the server: DNS works, so the count starts again. */
    fun syncOk() {
        if (settings.privateDnsBrokenCount != 0) settings.privateDnsBrokenCount = 0
    }

    private fun reset(v: Verdict): Verdict {
        syncOk()
        return v
    }

    companion object {
        const val BROKEN_IN_A_ROW = 3
        const val SUSPEND_MS = 24 * 60 * 60_000L
    }
}

/** A minimal DNS A query and the check of its answer (RFC 1035 4.1), for [AndroidDnsProbe]. */
object PlainDns {
    fun query(id: Int, host: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        // Header: id, flags (recursion desired), 1 question, no answer, authority or additional records.
        for (b in intArrayOf(id shr 8, id, 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0)) out.write(b and 0xff)
        for (label in host.trimEnd('.').split('.')) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            require(bytes.size in 1..63) { "bad host" }
            out.write(bytes.size)
            out.write(bytes)
        }
        for (b in intArrayOf(0, 0, 1, 0, 1)) out.write(b) // root, QTYPE A, QCLASS IN
        return out.toByteArray()
    }

    /** The response to query [id] answers it: a response, no error, at least one answer record. */
    fun answered(id: Int, response: ByteArray, length: Int = response.size): Boolean {
        if (length < 12) return false
        fun u8(i: Int) = response[i].toInt() and 0xff
        val sameId = (u8(0) shl 8 or u8(1)) == (id and 0xffff)
        val isResponse = u8(2) and 0x80 != 0
        val noError = u8(3) and 0x0f == 0
        val answers = u8(6) shl 8 or u8(7)
        return sameId && isResponse && noError && answers > 0
    }
}

/** [DnsProbe] on [network], the phone's active network. */
class AndroidDnsProbe(private val network: Network) : DnsProbe {
    override fun systemResolves(host: String): Boolean = try {
        network.getAllByName(host).isNotEmpty()
    } catch (e: java.io.IOException) { // UnknownHostException
        false
    }

    override fun plainDnsResolves(host: String): Boolean = RESOLVERS.any { asks(it, host) }

    private fun asks(resolver: ByteArray, host: String): Boolean = try {
        DatagramSocket().use { socket ->
            network.bindSocket(socket)
            socket.soTimeout = TIMEOUT_MS
            val id = java.security.SecureRandom().nextInt(0x10000)
            val q = PlainDns.query(id, host)
            socket.send(DatagramPacket(q, q.size, InetAddress.getByAddress(resolver), 53))
            val buf = ByteArray(512)
            val deadline = System.currentTimeMillis() + TIMEOUT_MS
            var ok = false
            while (!ok && System.currentTimeMillis() < deadline) {
                val p = DatagramPacket(buf, buf.size)
                socket.receive(p) // throws SocketTimeoutException after TIMEOUT_MS
                ok = PlainDns.answered(id, buf, p.length)
            }
            ok
        }
    } catch (e: SocketTimeoutException) {
        false
    } catch (e: java.io.IOException) {
        false
    }

    private companion object {
        const val TIMEOUT_MS = 3_000
        val RESOLVERS = listOf(byteArrayOf(1, 1, 1, 1), byteArrayOf(8, 8, 8, 8))
    }
}
