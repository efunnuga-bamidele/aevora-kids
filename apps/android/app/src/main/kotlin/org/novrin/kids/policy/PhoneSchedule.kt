package org.novrin.kids.policy

import android.Manifest
import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import org.novrin.kids.store.KeystoreStore
import org.novrin.kids.store.Settings
import kotlin.concurrent.thread

/**
 * The schedule's timing on the phone: [policy] builds a [PolicyManager] that measures fun time and, after every
 * evaluation, arms the boundary alarm and the fun-time tick.
 */
object PhoneSchedule {
    private const val TAG = "NovrinSchedule"

    @Volatile
    private var ticker: FunTicker? = null

    fun policy(
        context: Context,
        settings: Settings = Settings(KeystoreStore(context)),
        gateway: DevicePolicyGateway = AndroidDevicePolicyGateway(context),
    ): PolicyManager {
        val app = context.applicationContext
        return PolicyManager(gateway, settings, usage = AndroidUsageSource(app), onScheduleApplied = { applied(app, it) })
    }

    private fun applied(context: Context, status: ScheduleStatus) {
        ScheduleAlarm.arm(status, AndroidBoundaryAlarm(context))
        ticker?.applied(status)
    }

    /** Re-measures and re-applies the schedule; the result re-arms the timers. Call off the main thread. */
    fun reapply(context: Context) {
        try {
            policy(context).applySchedule()
        } catch (e: RuntimeException) {
            Log.w(TAG, "schedule re-apply failed", e)
        }
    }

    /**
     * Called once from Application.onCreate. SCREEN_ON/OFF reach only receivers registered at run time, so this is
     * where they are listened for; the tick is a Handler chain on its own thread, which costs nothing while the screen
     * is off (no alarm wake-ups) and runs while the process lives (the data firewall's VPN service keeps it alive;
     * the boundary alarm and every sync re-apply regardless).
     */
    fun start(context: Context) {
        val app = context.applicationContext
        val worker = HandlerThread("novrin-fun-tick").apply { start() }
        val handler = Handler(worker.looper)
        val tick = Runnable { reapply(app) }
        val t = FunTicker(object : TickScheduler {
            override fun schedule(delayMillis: Long) {
                handler.removeCallbacks(tick)
                handler.postDelayed(tick, delayMillis)
            }

            override fun cancel() = handler.removeCallbacks(tick)
        })
        ticker = t
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) = t.screen(intent.action == Intent.ACTION_SCREEN_ON, SystemClock.elapsedRealtime())
        }
        // Protected system broadcasts: no export flag needed, and none reaches us from other apps.
        app.registerReceiver(receiver, filter, null, handler)
        t.screen(app.getSystemService(PowerManager::class.java)?.isInteractive == true, SystemClock.elapsedRealtime())
    }
}

/** setAndAllowWhileIdle: fires in Doze, needs no exact-alarm permission (may be a few minutes late in deep Doze). */
private class AndroidBoundaryAlarm(private val context: Context) : BoundaryAlarm {
    override fun setAt(epochMillis: Long) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(
            context, 0, Intent(context, ScheduleAlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, epochMillis, pi)
    }
}

/** The boundary alarm: re-applies the schedule off the main thread, which arms the next one. */
class ScheduleAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext
        thread(name = "novrin-schedule-alarm") {
            try {
                PhoneSchedule.reapply(app)
            } finally {
                pending.finish()
            }
        }
    }
}

/**
 * Foreground events from UsageStatsManager. queryEvents returns an empty list, not an error, without usage access, so
 * access is checked first the way UsageStatsService does: the GET_USAGE_STATS app-op, or at its default the
 * PACKAGE_USAGE_STATS permission. Device Owner gets no exemption; the on-phone setup sets the app-op.
 */
private class AndroidUsageSource(private val context: Context) : UsageSource {
    override fun events(fromMillis: Long, toMillis: Long): List<ForegroundEvent>? {
        val usm = context.getSystemService(UsageStatsManager::class.java)
        if (usm == null || !hasAccess()) {
            if (loggedFor != fromMillis) {
                loggedFor = fromMillis
                Log.w("NovrinSchedule", "no usage access: fun minutes used stay at the last measure (0 if none today)")
            }
            return null
        }
        val out = mutableListOf<ForegroundEvent>()
        val events = usm.queryEvents(fromMillis, toMillis)
        val e = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            // ACTIVITY_RESUMED / ACTIVITY_PAUSED (API 29), the same values as MOVE_TO_FOREGROUND / MOVE_TO_BACKGROUND.
            // ACTIVITY_DESTROYED (24) is @hide: taken as a stop if the phone ever reports it.
            val kind = when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> ForegroundEvent.Kind.RESUMED
                UsageEvents.Event.ACTIVITY_PAUSED -> ForegroundEvent.Kind.PAUSED
                UsageEvents.Event.ACTIVITY_STOPPED, ACTIVITY_DESTROYED -> ForegroundEvent.Kind.STOPPED
                UsageEvents.Event.SCREEN_INTERACTIVE -> ForegroundEvent.Kind.SCREEN_INTERACTIVE
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> ForegroundEvent.Kind.SCREEN_NON_INTERACTIVE
                UsageEvents.Event.KEYGUARD_SHOWN -> ForegroundEvent.Kind.KEYGUARD_SHOWN
                UsageEvents.Event.DEVICE_SHUTDOWN -> ForegroundEvent.Kind.DEVICE_SHUTDOWN
                UsageEvents.Event.DEVICE_STARTUP -> ForegroundEvent.Kind.DEVICE_STARTUP
                else -> null
            }
            if (kind != null) out += ForegroundEvent(e.packageName ?: "", e.timeStamp, kind)
        }
        return out
    }

    private fun hasAccess(): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java) ?: return false
        val mode = ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return mode == AppOpsManager.MODE_ALLOWED || (
            mode == AppOpsManager.MODE_DEFAULT &&
                context.checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
            )
    }

    private companion object {
        /** The Lagos midnight of the day the missing access was last logged: once a day. */
        @Volatile
        var loggedFor = 0L

        const val ACTIVITY_DESTROYED = 24
    }
}
