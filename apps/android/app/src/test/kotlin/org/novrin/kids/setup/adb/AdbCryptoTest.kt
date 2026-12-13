package org.novrin.kids.setup.adb

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import javax.crypto.AEADBadTagException

internal fun rsaKeys(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

private fun hex(s: String): ByteArray = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

class AdbCryptoTest {
    private val keys = rsaKeys()

    @Test
    fun `HKDF-SHA256 matches RFC 5869 test case 1`() {
        val okm = hkdfSha256(
            ikm = ByteArray(22) { 0x0b },
            salt = hex("000102030405060708090a0b0c"),
            info = hex("f0f1f2f3f4f5f6f7f8f9"),
            length = 42,
        )
        assertArrayEquals(hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"), okm)
    }

    @Test
    fun `HKDF-SHA256 without salt matches RFC 5869 test case 3, the way pairing calls it`() {
        val okm = hkdfSha256(ikm = ByteArray(22) { 0x0b }, salt = null, info = ByteArray(0), length = 42)
        assertArrayEquals(hex("8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8"), okm)
    }

    @Test
    fun `the adb public key carries the modulus, n0inv and rr that adbd's RSA code expects`() {
        val pub = keys.public as RSAPublicKey
        val n = pub.modulus
        val bytes = AndroidPubkey.encode(pub)
        assertEquals(4 + 4 + 256 + 256 + 4, bytes.size)

        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(64, b.int) // modulus size in 32-bit words
        val n0inv = b.int.toLong() and 0xFFFFFFFFL
        val modulus = ByteArray(256).also { b.get(it) }
        val rr = ByteArray(256).also { b.get(it) }
        assertEquals(65537, b.int)

        fun fromLittleEndian(le: ByteArray) = BigInteger(1, le.reversedArray())
        assertEquals(n, fromLittleEndian(modulus))
        // n0inv = -1 / n mod 2^32, so n0inv * n[0] = -1 (all ones) mod 2^32.
        val r32 = BigInteger.ONE.shiftLeft(32)
        assertEquals(r32 - BigInteger.ONE, BigInteger.valueOf(n0inv).multiply(n).mod(r32))
        // rr = (2^2048)^2 mod n, the Montgomery constant.
        assertEquals(BigInteger.ONE.shiftLeft(4096).mod(n), fromLittleEndian(rr))
    }

    @Test
    fun `the pairing peer info is base64 of the key, a space, the name and a NUL`() {
        val pub = keys.public as RSAPublicKey
        val info = AndroidPubkey.withName(pub, "Novrin Kids setup")
        assertEquals(0.toByte(), info.last())
        val text = String(info, 0, info.size - 1, Charsets.US_ASCII)
        val (b64, name) = text.split(" ", limit = 2)
        assertEquals("Novrin Kids setup", name)
        assertArrayEquals(AndroidPubkey.encode(pub), Base64.getDecoder().decode(b64))
    }

    @Test
    fun `the self-signed client certificate parses, verifies and holds our public key`() {
        val cert = SelfSignedCert.create(keys)
        cert.verify(keys.public)
        cert.checkValidity()
        assertEquals(keys.public, cert.publicKey)
        assertEquals(3, cert.version)
        assertEquals("SHA256withRSA", cert.sigAlgName)
        assertEquals(cert.subjectX500Principal, cert.issuerX500Principal)
    }

    @Test
    fun `the pairing cipher counts nonces per direction and rejects tampering`() {
        val key = ByteArray(16) { it.toByte() }
        val ours = AdbPairing.PairingCipher(key)
        val theirs = AdbPairing.PairingCipher(key)
        val first = ours.seal("one".toByteArray())
        val second = ours.seal("two".toByteArray())
        assertEquals(3 + 16, first.size) // ciphertext plus the 16-byte GCM tag
        assertTrue(!first.contentEquals(ours.seal("one".toByteArray()))) // a new nonce each time
        assertEquals("one", String(theirs.open(first)))
        assertEquals("two", String(theirs.open(second)))

        val tampered = AdbPairing.PairingCipher(key).seal("hello".toByteArray()).also { it[0] = (it[0] + 1).toByte() }
        assertThrows(AEADBadTagException::class.java) { AdbPairing.PairingCipher(key).open(tampered) }
        // Out of order: the second message does not open with the first nonce.
        assertThrows(AEADBadTagException::class.java) { AdbPairing.PairingCipher(key).open(second) }
    }
}
