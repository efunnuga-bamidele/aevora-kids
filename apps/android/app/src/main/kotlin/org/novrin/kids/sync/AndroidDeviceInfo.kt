package org.novrin.kids.sync

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import org.novrin.kids.policy.DevicePolicyGateway
import org.novrin.kids.policy.PolicyManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** [AppSource] on PackageManager. */
class AndroidAppSource(context: Context) : AppSource {
    private val pm = context.applicationContext.packageManager

    override fun launchable(): List<InstalledApp> {
        @Suppress("DEPRECATION") // the flags overload needs API 33; minSdk is 29
        val found = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), PackageManager.MATCH_ALL)
        return found.map { it.activityInfo.applicationInfo }.distinctBy { it.packageName }.map(::toApp)
    }

    // MATCH_UNINSTALLED_PACKAGES also finds a package hidden with setApplicationHidden.
    override fun app(pkg: String): InstalledApp? = try {
        @Suppress("DEPRECATION")
        toApp(pm.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES))
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    private fun toApp(info: ApplicationInfo) = InstalledApp(
        info.packageName,
        info.loadLabel(pm).toString(),
        (info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0,
    )
}

/**
 * [Locator] on LocationManager. As Device Owner it grants itself the location permissions and turns location on first
 * (off again on release, if it was off).
 * The sync worker runs with no activity or foreground service, so on API 29+ that is background access and needs
 * ACCESS_BACKGROUND_LOCATION as well. Coordinates are never logged.
 */
class AndroidLocator(
    context: Context,
    private val dpm: DevicePolicyGateway,
    /** [PolicyManager.turnOnLocation]: records whether Novrin turned it on, so the release turns it back off. */
    private val turnOnLocation: () -> Unit,
) : Locator {
    private val lm = context.applicationContext.getSystemService(LocationManager::class.java)

    @Suppress("MissingPermission") // granted just above through setPermissionGrantState
    override fun currentFix(): Fix? {
        if (!dpm.isDeviceOwner || !LOCATE_PERMISSIONS.all { dpm.grantRuntimePermission(it) }) return null
        turnOnLocation()
        val providers = lm.getProviders(true)
        var best: Location? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val provider = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .firstOrNull { it in providers }
            if (provider != null) {
                val result = AtomicReference<Location?>()
                val done = CountDownLatch(1)
                val cancel = CancellationSignal()
                val executor = Executors.newSingleThreadExecutor()
                try {
                    lm.getCurrentLocation(provider, cancel, executor) { result.set(it); done.countDown() }
                    if (!done.await(TIMEOUT_S, TimeUnit.SECONDS)) cancel.cancel()
                } finally {
                    executor.shutdown()
                }
                best = result.get()
            }
        }
        if (best == null) best = providers.mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
        return best?.let { Fix(it.latitude, it.longitude, it.accuracy.toDouble(), it.time) }
    }

    private companion object {
        const val TIMEOUT_S = 30L
        val LOCATE_PERMISSIONS = PolicyManager.LOCATE_PERMISSIONS
    }
}
