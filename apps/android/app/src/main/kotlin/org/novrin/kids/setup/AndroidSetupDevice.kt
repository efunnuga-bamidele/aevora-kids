package org.novrin.kids.setup

import android.accounts.AccountManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.os.Build
import android.provider.Settings.Global
import org.novrin.kids.admin.Provisioning
import org.novrin.kids.policy.SetupModeWorker
import org.novrin.kids.setup.adb.AccountEntry
import org.novrin.kids.setup.adb.ConnectResult
import org.novrin.kids.setup.adb.OwnerResult
import org.novrin.kids.setup.adb.PairResult
import org.novrin.kids.setup.adb.SetupShell
import org.novrin.kids.store.EnrolmentState
import org.novrin.kids.store.KeystoreStore
import org.novrin.kids.store.Settings
import org.novrin.kids.store.StoreUnreadableException
import org.novrin.kids.sync.Enroller

class AndroidSetupDevice(context: Context) : SetupDevice {
    private val context = context.applicationContext
    private val settings get() = Settings(KeystoreStore(context))

    override val sdkInt: Int = Build.VERSION.SDK_INT
    override val isXiaomi: Boolean = isXiaomiFamily(Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty())

    override fun developerOptionsOn(): Boolean =
        Global.getInt(context.contentResolver, Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1

    override fun isDeviceOwner(): Boolean =
        context.getSystemService(DevicePolicyManager::class.java).isDeviceOwnerApp(context.packageName)

    override fun isEnrolled(): Boolean = settings.enrolmentState == EnrolmentState.ENROLLED

    // A Device Owner sees every account; before that the list is (nearly) empty, which is why the connection lists them.
    override fun visibleAccounts(): List<AccountEntry> =
        AccountManager.get(context).accounts.map { AccountEntry(it.type, it.name) }

    /**
     * The same hour of setup mode an enrolment starts ([Enroller.SETUP_MODE_AFTER_ENROLMENT_MS]), so accounts can be
     * signed back in on a phone that was enrolled before; a phone not yet enrolled is in setup mode until it is.
     * Then what QR provisioning does: protections applied (with setup mode's exceptions) and a sync.
     */
    override fun onDeviceOwner() {
        val now = System.currentTimeMillis()
        try {
            val s = settings
            val until = maxOf(s.setupModeUntil, now + Enroller.SETUP_MODE_AFTER_ENROLMENT_MS)
            s.setupModeUntil = until
            SetupModeWorker.scheduleEnd(context, until, now)
        } catch (e: StoreUnreadableException) {
            // Never setup mode on an unreadable store (Settings.isSetupMode); the protections still apply below.
        }
        Provisioning.onProvisioned(context, adminExtras = null)
    }
}

/**
 * The Wireless debugging connection. TODO(merge with org.novrin.kids.setup.adb): return the real adb shell from that
 * package here; until it lands every call reports that it is not ready, so the checklist stops at pairing.
 */
fun setupShell(@Suppress("UNUSED_PARAMETER") context: Context): SetupShell = NotReadyShell

private object NotReadyShell : SetupShell {
    private const val MSG = "this build cannot connect yet"
    override suspend fun pair(code: String, port: Int?): PairResult = PairResult.Failed(MSG)
    override suspend fun connect(): ConnectResult = ConnectResult.Failed(MSG)
    override suspend fun listAccounts(): List<AccountEntry>? = null
    override suspend fun userCount(): Int? = null
    override suspend fun deviceOwner(): String? = null
    override suspend fun setDeviceOwner(): OwnerResult = OwnerResult.Failed(MSG)
    override fun forget() = Unit
}
