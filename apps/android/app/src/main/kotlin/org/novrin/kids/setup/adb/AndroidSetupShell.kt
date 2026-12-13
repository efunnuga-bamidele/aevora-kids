package org.novrin.kids.setup.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.ssl.SSLSockets
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.github.muntashirakon.crypto.spake2.Spake2Context
import io.github.muntashirakon.crypto.spake2.Spake2Role
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.InetAddress
import java.net.NetworkInterface
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.ProviderException
import java.security.interfaces.RSAPrivateCrtKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import kotlin.coroutines.resume

/**
 * The [SetupShell] on a phone: [AdbSetupShell] with the adb key sealed in app-private no-backup storage, mDNS
 * discovery limited to this phone's own services, and SPAKE2 bound to the TLS session for pairing.
 */
class AndroidSetupShell private constructor(core: SetupShell) : SetupShell by core {
    companion object {
        @Volatile
        private var instance: SetupShell? = null

        /** One shell per process, so the connection and its lock are shared by every screen that uses it. */
        fun create(context: Context): SetupShell = instance ?: synchronized(this) {
            instance ?: context.applicationContext.let { app ->
                AndroidSetupShell(AdbSetupShell(KeystoreAdbKeys(app), NsdAdbDiscovery(app), AndroidPairingBinding))
            }.also { instance = it }
        }
    }
}

/**
 * This app's RSA-2048 adb key, stored as PKCS#8 sealed with an AES-256-GCM key that never leaves the Android
 * Keystore, in noBackupFilesDir (never in a backup or a device transfer). Never logged or exported.
 */
internal class KeystoreAdbKeys(context: Context) : AdbKeys {
    private val file = File(context.noBackupFilesDir, FILE)

    @Synchronized
    override fun load(): KeyPair? {
        if (!file.exists()) return null
        return try {
            val sealed = file.readBytes()
            val key = keystoreKey(create = false) ?: throw GeneralSecurityException("sealing key missing")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
            cipher.updateAAD(AAD)
            val pkcs8 = cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
            val rsa = KeyFactory.getInstance("RSA")
            val priv = rsa.generatePrivate(PKCS8EncodedKeySpec(pkcs8)) as RSAPrivateCrtKey
            pkcs8.fill(0)
            KeyPair(rsa.generatePublic(RSAPublicKeySpec(priv.modulus, priv.publicExponent)), priv)
        } catch (e: GeneralSecurityException) {
            // Unreadable (Keystore key lost, e.g. after a lock-screen reset): forget it; pairing again makes a new one.
            delete()
            null
        } catch (e: ProviderException) {
            delete()
            null
        }
    }

    @Synchronized
    override fun loadOrCreate(): KeyPair = load() ?: create()

    private fun create(): KeyPair {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val pkcs8 = pair.private.encoded
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keystoreKey(create = true))
        cipher.updateAAD(AAD)
        val sealed = cipher.iv + cipher.doFinal(pkcs8)
        pkcs8.fill(0)
        val tmp = File(file.parentFile, "$FILE.tmp")
        tmp.writeBytes(sealed)
        check(tmp.renameTo(file)) { "could not store the adb key" }
        return pair
    }

    @Synchronized
    override fun delete() {
        file.delete()
        File(file.parentFile, "$FILE.tmp").delete()
        runCatching { KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.deleteEntry(ALIAS) }
    }

    private fun keystoreKey(create: Boolean): SecretKey? {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(ALIAS, null) as SecretKey?)?.let { return it }
        if (!create) return null
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private companion object {
        const val FILE = "setup_adb_key"
        const val ALIAS = "novrin_setup_adb_v1"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        val AAD = "novrin setup adb key v1".toByteArray()
    }
}

/**
 * Finds Wireless debugging's mDNS services. Every phone on the Wi-Fi advertises its own, so only a service whose
 * resolved address belongs to this phone is accepted; the caller then connects to 127.0.0.1 on its port.
 */
internal class NsdAdbDiscovery(context: Context) : AdbDiscovery {
    private val nsd = context.getSystemService(NsdManager::class.java)

    override suspend fun pairingPort(): Int? = find(PAIRING)
    override suspend fun connectPort(): Int? = find(CONNECT)

    private suspend fun find(type: String): Int? = withTimeoutOrNull(DISCOVERY_MS) {
        val found = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) { found.trySend(info) }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { found.close() }
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
        try {
            for (info in found) {
                val resolved = resolve(info) ?: continue
                if (resolved.port > 0 && addresses(resolved).any(::isThisPhone)) return@withTimeoutOrNull resolved.port
            }
            null
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
    }

    // resolveService is deprecated on Android 14+ in favour of registerServiceInfoCallback, but works on every
    // version this app supports (minSdk 29) and resolves one service at a time, which is all this needs.
    @Suppress("DEPRECATION")
    private suspend fun resolve(info: NsdServiceInfo): NsdServiceInfo? = suspendCancellableCoroutine { cont ->
        val listener = object : NsdManager.ResolveListener {
            override fun onServiceResolved(resolved: NsdServiceInfo) { if (cont.isActive) cont.resume(resolved) }
            override fun onResolveFailed(failed: NsdServiceInfo, errorCode: Int) { if (cont.isActive) cont.resume(null) }
        }
        try {
            nsd.resolveService(info, listener)
        } catch (e: IllegalArgumentException) {
            cont.resume(null)
            return@suspendCancellableCoroutine
        }
        cont.invokeOnCancellation {
            if (Build.VERSION.SDK_INT >= 34) runCatching { nsd.stopServiceResolution(listener) }
        }
    }

    @Suppress("DEPRECATION")
    private fun addresses(info: NsdServiceInfo): List<InetAddress> =
        if (Build.VERSION.SDK_INT >= 34) info.hostAddresses else listOfNotNull(info.host)

    private fun isThisPhone(address: InetAddress): Boolean = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .flatMap { it.inetAddresses.toList() }
            .any { it.address.contentEquals(address.address) }
    } catch (e: java.net.SocketException) {
        false
    }

    private companion object {
        const val PAIRING = "_adb-tls-pairing._tcp"
        const val CONNECT = "_adb-tls-connect._tcp"
        const val DISCOVERY_MS = 8_000L
    }
}

/** RFC 5705 keying material from Conscrypt and SPAKE2 from spake2-android (LGPL-3.0, THIRD_PARTY_NOTICES.md). */
internal object AndroidPairingBinding : PairingBinding {
    // adb passes the C strings with their terminating NUL (sizeof), so the names here carry it too.
    private val CLIENT_NAME = "adb pair client\u0000".toByteArray()
    private val SERVER_NAME = "adb pair server\u0000".toByteArray()

    override fun exportKeyingMaterial(socket: SSLSocket, label: String, length: Int): ByteArray =
        SSLSockets.exportKeyingMaterial(socket, label, null, length) ?: throw SSLException("no keying material")

    override fun spake2(): Spake2 = object : Spake2 {
        private val ctx = Spake2Context(Spake2Role.Alice, CLIENT_NAME, SERVER_NAME)
        override fun message(password: ByteArray): ByteArray = ctx.generateMessage(password)
        override fun key(theirMessage: ByteArray): ByteArray = try {
            ctx.processMessage(theirMessage)
        } finally {
            ctx.destroy()
        }
    }
}
