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

    override fun setUninstallBlocked(blocked: Boolean) { uninstallBlockedFlag = blocked }

    override fun isUninstallBlocked() = uninstallBlockedFlag

    override fun setUserControlDisabled(disabled: Boolean) { userControlDisabledFlag = disabled }

    override fun addUserRestriction(restriction: String) { restrictions += restriction }

    override fun clearUserRestriction(restriction: String) { restrictions -= restriction }

    override fun userRestrictions(): Set<String> = restrictions.toSet()

    override fun lockNow() { lockCount++ }

    override fun setPackagesSuspended(packages: Set<String>, suspended: Boolean): Set<String> {
        val ok = packages - unsuspendable
        if (suspended) this.suspended += ok else this.suspended -= ok
        return packages - ok
    }

    override fun suspendedPackages(): Set<String> = suspended.toSet()

    override fun grantRuntimePermission(permission: String): Boolean { granted += permission; return true }

    override fun launchablePackages() = launchable

    override fun alwaysAllowedPackages() = exempt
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
