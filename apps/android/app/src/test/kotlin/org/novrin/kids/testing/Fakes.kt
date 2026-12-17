package org.novrin.kids.testing

import org.novrin.kids.policy.DeviceActions
import org.novrin.kids.policy.DevicePolicyGateway
import org.novrin.kids.store.KeyValueStore
import org.novrin.kids.store.StoreUnreadableException

class MemoryStore : KeyValueStore {
    val map = mutableMapOf<String, String>()

    override fun get(key: String): String? = map[key]

    override fun put(key: String, value: String?) {
        if (value == null) map.remove(key) else map[key] = value
    }
}

/** A store whose Keystore key is gone: every read and write fails the way [org.novrin.kids.store.KeystoreStore] does. */
class UnreadableStore : KeyValueStore {
    override fun get(key: String): String? = throw StoreUnreadableException("key lost")

    override fun put(key: String, value: String?) = throw StoreUnreadableException("key lost")
}

class RecordingActions : DeviceActions {
    val calls = mutableListOf<String>()

    override fun lock() { calls += "lock" }

    override fun unlock() { calls += "unlock" }

    override fun startBedtime() { calls += "bedtime" }

    override fun endBedtime() { calls += "endBedtime" }

    override fun addBonus(minutes: Int) { calls += "bonus $minutes" }
}

class FakeGateway(override var isDeviceOwner: Boolean) : DevicePolicyGateway {
    var uninstallBlockedFlag = false
    var userControlDisabledFlag = false
    val restrictions = mutableSetOf<String>()
    val suspended = mutableSetOf<String>()
    var lockCount = 0
    val granted = mutableSetOf<String>()
    var launchable = setOf("org.novrin.kids", "com.dialer", "com.sms", "com.game", "com.video")
    var unsuspendable = setOf<String>()
    var exempt = setOf("org.novrin.kids", "com.dialer", "com.sms")
    var deviceOwnerCleared = false
    /** Names of the calls that throw, as a broken DevicePolicyManager would. */
    val failing = mutableSetOf<String>()
    /** Every policy-changing call, in order. */
    val log = mutableListOf<String>()

    private fun call(name: String) {
        log += name
        if (name in failing) throw SecurityException("$name failed")
    }

    override fun setUninstallBlocked(blocked: Boolean) { call("setUninstallBlocked"); uninstallBlockedFlag = blocked }

    override fun isUninstallBlocked() = uninstallBlockedFlag

    override fun setUserControlDisabled(disabled: Boolean) { call("setUserControlDisabled"); userControlDisabledFlag = disabled }

    override fun addUserRestriction(restriction: String) { call("addUserRestriction"); restrictions += restriction }

    override fun clearUserRestriction(restriction: String) { call("clearUserRestriction"); restrictions -= restriction }

    override fun userRestrictions(): Set<String> = restrictions.toSet()

    override fun lockNow() { lockCount++ }

    /** Runs at the start of every setPackagesSuspended call, on the caller's thread (to pause it in a race). */
    var onSetPackagesSuspended: (Set<String>, Boolean) -> Unit = { _, _ -> }

    override fun setPackagesSuspended(packages: Set<String>, suspended: Boolean): Set<String> {
        onSetPackagesSuspended(packages, suspended)
        call("setPackagesSuspended")
        touched += packages
        val ok = packages - unsuspendable
        if (suspended) this.suspended += ok else this.suspended -= ok
        return packages - ok
    }

    override fun suspendedPackages(): Set<String> = suspended.toSet()

    override fun grantRuntimePermission(permission: String): Boolean { granted += permission; return true }

    override fun resetRuntimePermission(permission: String) { call("resetRuntimePermission"); granted -= permission }

    override fun clearDeviceOwner() {
        call("clearDeviceOwner")
        deviceOwnerCleared = true
        isDeviceOwner = false
    }

    var alwaysOnVpnSet = false

    override fun setAlwaysOnVpn(enabled: Boolean) { call("setAlwaysOnVpn"); alwaysOnVpnSet = enabled }

    override fun launchablePackages() = launchable

    /** Every installed package, for an install approval's snapshot. */
    val installed = mutableSetOf<String>()

    override fun installedPackages(): Set<String> = installed.toSet()

    override fun alwaysAllowedPackages() = exempt

    var cameraOff = false
    var dnsHost: String? = null
    val hidden = mutableSetOf<String>()
    val blockedPackages = mutableSetOf<String>()
    /** Every package an app-control call touched. */
    val touched = mutableListOf<String>()
    var notInstalled = setOf<String>()
    var locationOn = false

    override fun setCameraDisabled(disabled: Boolean) { call("setCameraDisabled"); cameraOff = disabled }

    override fun privateDnsHost() = dnsHost

    /** What setPrivateDnsHost returns; non-zero (an error) leaves the mode unchanged, as the platform does. */
    var privateDnsResult = 0

    override fun setPrivateDnsHost(host: String?): Int {
        call("setPrivateDnsHost")
        if (privateDnsResult == 0) dnsHost = host
        return privateDnsResult
    }

    override fun setApplicationHidden(pkg: String, hidden: Boolean): Boolean {
        call("setApplicationHidden"); touched += pkg
        if (pkg in notInstalled) return false
        if (hidden) this.hidden += pkg else this.hidden -= pkg
        return true
    }

    override fun setPackageUninstallBlocked(pkg: String, blocked: Boolean) {
        call("setPackageUninstallBlocked"); touched += pkg
        if (blocked) blockedPackages += pkg else blockedPackages -= pkg
    }

    override fun hiddenPackages(): Set<String> = hidden.toSet()

    override fun uninstallBlockedPackages(): Set<String> = blockedPackages.toSet()

    override fun setLocationEnabled(enabled: Boolean) { call("setLocationEnabled"); locationOn = enabled }

    override fun isLocationEnabled() = locationOn

    var systemApps = setOf<String>()
    var roleHolders = setOf<String>()

    override fun neverTouchFacts() = org.novrin.kids.policy.NeverTouchFacts(systemApps, launchable, roleHolders)
}

/** Scripted Supabase: answers by "METHOD path-prefix" (longest match wins); records every request. */
class FakeHttp : org.novrin.kids.sync.HttpClient {
    val requests: MutableList<org.novrin.kids.sync.HttpRequest> = java.util.Collections.synchronizedList(mutableListOf())
    val routes = mutableMapOf<String, org.novrin.kids.sync.HttpResponse>()
    var offline = false

    fun on(method: String, pathPrefix: String, code: Int, body: String) {
        routes["$method $pathPrefix"] = org.novrin.kids.sync.HttpResponse(code, body)
    }

    fun paths(method: String? = null) = requests.filter { method == null || it.method == method }.map { it.url.removePrefix(BASE) }

    override fun send(request: org.novrin.kids.sync.HttpRequest): org.novrin.kids.sync.HttpResponse {
        if (offline) throw java.io.IOException("offline")
        requests += request
        val path = request.url.removePrefix(BASE)
        return routes.entries.filter { (k, _) -> k.substringBefore(' ') == request.method && path.startsWith(k.substringAfter(' ')) }
            .maxByOrNull { it.key.length }?.value ?: org.novrin.kids.sync.HttpResponse(404, "{}")
    }

    companion object {
        const val BASE = "https://example.supabase.co"
    }
}
