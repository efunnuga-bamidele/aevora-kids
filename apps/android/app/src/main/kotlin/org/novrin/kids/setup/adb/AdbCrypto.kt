package org.novrin.kids.setup.adb

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.math.BigInteger
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPair
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/** adbd's RSA public key format (AOSP libcrypto_utils android_pubkey.cpp), base64 plus a name, as in adb_keys. */
internal object AndroidPubkey {
    private const val MODULUS_BYTES = 256

    fun encode(key: RSAPublicKey): ByteArray {
        require(key.modulus.bitLength() <= MODULUS_BYTES * 8) { "adb keys are RSA-2048" }
        val n = key.modulus
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0inv = r32.subtract(n.mod(r32).modInverse(r32)).toLong().toInt() // -1 / n[0] mod 2^32
        val rr = BigInteger.ONE.shiftLeft(MODULUS_BYTES * 8).modPow(BigInteger.valueOf(2), n)
        return ByteBuffer.allocate(12 + 2 * MODULUS_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(MODULUS_BYTES / 4).putInt(n0inv)
            .put(littleEndian(n)).put(littleEndian(rr))
            .putInt(key.publicExponent.toInt())
            .array()
    }

    /** `base64(struct) name` followed by a NUL, as sent in the pairing peer info. */
    fun withName(key: RSAPublicKey, name: String): ByteArray =
        (Base64.getEncoder().encodeToString(encode(key)) + " " + name).toByteArray() + 0.toByte()

    private fun littleEndian(v: BigInteger): ByteArray {
        val be = v.toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
        return ByteArray(MODULUS_BYTES).also { out -> be.reversed().forEachIndexed { i, b -> out[i] = b } }
    }
}

/**
 * A minimal self-signed X.509 v3 certificate (SHA256withRSA, CN=00, no extensions) for the TLS client
 * certificate adbd asks for. adbd only compares the certificate's public key with its paired keys.
 */
internal object SelfSignedCert {
    fun create(keys: KeyPair): X509Certificate {
        val sigAlg = seq(oid(byteArrayOf(0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 0x01, 0x01, 0x0b)), byteArrayOf(0x05, 0x00))
        val name = seq(set(seq(oid(byteArrayOf(0x55, 0x04, 0x03)), tlv(0x0c, "00".toByteArray()))))
        val validity = seq(tlv(0x17, "000101000000Z".toByteArray()), tlv(0x18, "21000101000000Z".toByteArray()))
        val tbs = seq(
            tlv(0xa0, tlv(0x02, byteArrayOf(2))), // version v3
            tlv(0x02, byteArrayOf(1)), // serial
            sigAlg, name, validity, name,
            keys.public.encoded, // SubjectPublicKeyInfo
        )
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(keys.private)
            update(tbs)
            sign()
        }
        val der = seq(tbs, sigAlg, tlv(0x03, byteArrayOf(0) + signature))
        return CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate
    }

    private fun oid(body: ByteArray) = tlv(0x06, body)
    private fun seq(vararg parts: ByteArray) = tlv(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })
    private fun set(vararg parts: ByteArray) = tlv(0x31, parts.fold(ByteArray(0)) { a, b -> a + b })

    private fun tlv(tag: Int, body: ByteArray): ByteArray {
        val len = body.size
        val lenBytes = when {
            len < 0x80 -> byteArrayOf(len.toByte())
            len < 0x100 -> byteArrayOf(0x81.toByte(), len.toByte())
            else -> byteArrayOf(0x82.toByte(), (len shr 8).toByte(), len.toByte())
        }
        return byteArrayOf(tag.toByte()) + lenBytes + body
    }
}

/** TLS 1.3 for adbd: our key and certificate as the client identity; adbd's self-signed certificate accepted. */
internal object AdbTls {
    fun context(keys: KeyPair, cert: X509Certificate): SSLContext = SSLContext.getInstance("TLSv1.3").apply {
        init(arrayOf<KeyManager>(ClientKeyManager(keys.private, cert)), arrayOf<TrustManager>(AcceptAll), null)
    }

    private class ClientKeyManager(private val key: PrivateKey, private val cert: X509Certificate) : X509ExtendedKeyManager() {
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out java.security.Principal>?, socket: Socket?) =
            if (keyType?.any { it.startsWith("RSA") } != false) ALIAS else null
        override fun getClientAliases(keyType: String?, issuers: Array<out java.security.Principal>?) = arrayOf(ALIAS)
        override fun getServerAliases(keyType: String?, issuers: Array<out java.security.Principal>?) = null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out java.security.Principal>?, socket: Socket?) = null
        override fun getCertificateChain(alias: String?) = if (alias == ALIAS) arrayOf(cert) else null
        override fun getPrivateKey(alias: String?) = if (alias == ALIAS) key else null
    }

    // adbd's certificate is self-signed and changes; we only ever connect to 127.0.0.1. Pairing is protected
    // by SPAKE2 bound to the TLS session's exported keying material, not by this certificate.
    @Suppress("CustomX509TrustManager", "TrustAllX509TrustManager")
    private object AcceptAll : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private const val ALIAS = "adb"
}

/** HKDF-SHA256 (RFC 5869). */
internal fun hkdfSha256(ikm: ByteArray, salt: ByteArray?, info: ByteArray, length: Int): ByteArray {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(salt?.takeIf { it.isNotEmpty() } ?: ByteArray(32), "HmacSHA256"))
    val prk = mac.doFinal(ikm)
    mac.init(SecretKeySpec(prk, "HmacSHA256"))
    val out = ByteArrayOutputStream()
    var block = ByteArray(0)
    var counter = 1
    while (out.size() < length) {
        mac.update(block)
        mac.update(info)
        mac.update(counter++.toByte())
        block = mac.doFinal()
        out.write(block)
    }
    return out.toByteArray().copyOf(length)
}

/** The SPAKE2 step, as BoringSSL does it (role Alice, names "adb pair client" / "adb pair server"). */
internal interface Spake2 {
    fun message(password: ByteArray): ByteArray
    fun key(theirMessage: ByteArray): ByteArray
}

/**
 * The client side of adb's pairing protocol (AOSP adb/pairing_connection): TLS, SPAKE2 over the code plus
 * the TLS exported keying material, then AES-128-GCM-sealed peer info carrying our public key.
 */
internal object AdbPairing {
    const val EXPORT_LABEL = "adb-label\u0000"
    const val EXPORT_LENGTH = 64
    private const val HEADER_VERSION: Byte = 1
    private const val TYPE_SPAKE2: Byte = 0
    private const val TYPE_PEER_INFO: Byte = 1
    private const val PEER_INFO_SIZE = 8192
    private val HKDF_INFO = "adb pairing_auth aes-128-gcm key".toByteArray()

    class WrongCodeException : IOException("pairing code rejected")

    /**
     * Pairs over [socket] (TLS handshake done). [exported] is the socket's RFC 5705 keying material for
     * [EXPORT_LABEL]. Throws [WrongCodeException] when the code does not match.
     */
    fun pair(socket: SSLSocket, exported: ByteArray, code: String, spake: Spake2, peerInfo: ByteArray) {
        val input = DataInputStream(socket.inputStream)
        val output = DataOutputStream(socket.outputStream)
        val ourMsg = spake.message(code.toByteArray() + exported)
        writePacket(output, TYPE_SPAKE2, ourMsg)
        val theirMsg = readPacket(input, TYPE_SPAKE2)
        val cipher = PairingCipher(hkdfSha256(spake.key(theirMsg), null, HKDF_INFO, 16))

        require(peerInfo.size < PEER_INFO_SIZE)
        val info = ByteArray(PEER_INFO_SIZE).also { it[0] = 0; peerInfo.copyInto(it, 1) } // type 0: RSA public key
        writePacket(output, TYPE_PEER_INFO, cipher.seal(info))
        // adbd hangs up on a wrong code instead of answering, so a closed stream here means the same thing.
        val theirs = try {
            readPacket(input, TYPE_PEER_INFO)
        } catch (e: IOException) {
            throw WrongCodeException().apply { initCause(e) }
        }
        try {
            cipher.open(theirs)
        } catch (e: AEADBadTagException) {
            throw WrongCodeException().apply { initCause(e) }
        }
    }

    private fun writePacket(out: DataOutputStream, type: Byte, payload: ByteArray) {
        out.writeByte(HEADER_VERSION.toInt())
        out.writeByte(type.toInt())
        out.writeInt(payload.size) // big-endian
        out.write(payload)
        out.flush()
    }

    private fun readPacket(input: DataInputStream, type: Byte): ByteArray {
        val version = input.readByte()
        val got = input.readByte()
        val size = input.readInt()
        if (version != HEADER_VERSION || got != type || size !in 1..2 * PEER_INFO_SIZE) {
            throw IOException("unexpected pairing packet")
        }
        return ByteArray(size).also { input.readFully(it) }
    }

    /** AES-128-GCM with a 12-byte little-endian counter IV per direction, as adb's aes_128_gcm.cpp. */
    class PairingCipher(private val key: ByteArray) {
        private var encCounter = 0L
        private var decCounter = 0L

        fun seal(plain: ByteArray): ByteArray = crypt(Cipher.ENCRYPT_MODE, encCounter++, plain)
        fun open(sealed: ByteArray): ByteArray = crypt(Cipher.DECRYPT_MODE, decCounter++, sealed)

        private fun crypt(mode: Int, counter: Long, data: ByteArray): ByteArray {
            val iv = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putLong(counter).array()
            return Cipher.getInstance("AES/GCM/NoPadding").run {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
                doFinal(data)
            }
        }
    }
}
