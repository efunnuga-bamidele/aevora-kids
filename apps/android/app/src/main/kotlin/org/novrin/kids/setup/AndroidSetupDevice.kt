package org.novrin.kids.setup

import android.Manifest
import android.accounts.AccountManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager
import android.provider.Settings.Global
import org.novrin.kids.admin.Provisioning
import org.novrin.kids.policy.AndroidDevicePolicyGateway
import org.novrin.kids.policy.SetupModeWorker
import org.novrin.kids.setup.adb.AccountEntry
import org.novrin.kids.setup.adb.AndroidSetupShell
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

    // The permission exists from Android 17; the checklist asks only there (needsLocalNetworkPermission).
    override fun localNetworkGranted(): Boolean = Build.VERSION.SDK_INT >= LOCAL_NETWORK_PERMISSION_SDK &&
        context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    // A Device Owner sees every account; before that the list is (nearly) empty, which is why the connection lists them.
    override fun visibleAccounts(): List<AccountEntry> =
        AccountManager.get(context).accounts.map { AccountEntry(it.type, it.name) }

    /**
     * The same hour of setup mode an enrolment starts ([Enroller.SETUP_MODE_AFTER_ENROLMENT_MS]), so accounts can be
     * signed back in. It ends on time even if the phone is never linked ([Settings.setupModeEndsUnenrolled]); linking
     * starts another hour. Then what QR provisioning does: protections applied (with setup mode's exceptions) and a sync.
     */
    override fun onDeviceOwner() {
        val now = System.currentTimeMillis()
        try {
            val s = settings
            val until = maxOf(s.setupModeUntil, now + Enroller.SETUP_MODE_AFTER_ENROLMENT_MS)
            s.setupModeUntil = until
            s.setupModeEndsUnenrolled = true
            SetupModeWorker.scheduleEnd(context, until, now)
        } catch (e: StoreUnreadableException) {
            // Never setup mode on an unreadable store (Settings.isSetupMode); the protections still apply below.
        }
        Provisioning.onProvisioned(context, adminExtras = null)
    }

    override fun turnOffDebugging() {
        AndroidDevicePolicyGateway(context).addUserRestriction(UserManager.DISALLOW_DEBUGGING_FEATURES)
    }
}

/** The Wireless debugging connection to this phone's own adbd (one per process). */
fun setupShell(context: Context): SetupShell = AndroidSetupShell.create(context)

private object SetupChecklistHolder {
    @Volatile
    var instance: SetupChecklist? = null
}

/** The on-phone setup checklist (one per process), shared by the setup screen and the pairing notification. */
fun setupChecklist(context: Context): SetupChecklist = SetupChecklistHolder.instance ?: synchronized(SetupChecklistHolder) {
    SetupChecklistHolder.instance ?: context.applicationContext.let { app ->
        SetupChecklist(setupShell(app), StoreSetupNotes(KeystoreStore(app)), AndroidSetupDevice(app))
    }.also { SetupChecklistHolder.instance = it }
}
