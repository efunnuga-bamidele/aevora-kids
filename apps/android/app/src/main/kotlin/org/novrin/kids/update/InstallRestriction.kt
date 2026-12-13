package org.novrin.kids.update

import org.novrin.kids.policy.DevicePolicyGateway
import org.novrin.kids.policy.PolicyManager
import org.novrin.kids.policy.Protection
import org.novrin.kids.store.Settings
import org.novrin.kids.store.StoreUnreadableException
import org.novrin.kids.sync.Clock

/**
 * DISALLOW_INSTALL_APPS ([Protection.INSTALL_APPS]) also stops the Device Owner's own installs, so the update lifts
 * it for the install session and puts it back when the install ends. After a successful update the new version's
 * MY_PACKAGE_REPLACED re-applies every protection as well (policy.ReapplyReceiver).
 *
 * The lift is recorded in [Settings.installRestrictionLiftedAt] before the restriction is cleared. Putting it back
 * always re-applies the protections from [Settings] ([PolicyManager.applyProtections]), so a parent's change made
 * during the install is kept. If the process dies between lift and commit no status broadcast ever comes; every
 * update and sync run calls [recoverIfAbandoned], which puts it back once no install session of ours is active or
 * the lift is older than [STALE_MILLIS].
 */
class InstallRestriction(
    private val dpm: DevicePolicyGateway,
    private val settings: Settings,
    private val clock: Clock,
    /** Whether an install session of this app is being written or is committed and not finished. */
    private val hasActiveSession: () -> Boolean,
) {
    /** Records the lift, then clears the restriction. */
    fun lift() {
        settings.installRestrictionLiftedAt = clock.nowMillis()
        dpm.clearUserRestriction(Protection.INSTALL_APPS.restriction)
        // The parent's `installs` control may also block installs from files; lifted too in case it stops this one.
        dpm.clearUserRestriction(Protection.INSTALL_UNKNOWN_SOURCES.restriction)
    }

    /** Re-applies every protection from [Settings] and clears the record. */
    fun restore() {
        try {
            PolicyManager(dpm, settings, clock).applyProtections()
        } finally {
            settings.installRestrictionLiftedAt = 0L
        }
    }

    /**
     * An install lifted the restriction and has not ended: its session is still going, or the lift is younger than
     * [STALE_MILLIS] (between lift and the session's creation no session exists yet).
     */
    fun installInProgress(): Boolean {
        val liftedAt = settings.installRestrictionLiftedAt
        return liftedAt != 0L && (recent(liftedAt) || hasActiveSession())
    }

    /**
     * Re-applies every protection from [Settings] unless an install holds the restriction lifted; then false. An
     * unreadable store re-applies (fail closed). Callers outside the update run it under [Updater.unlessUpdating].
     */
    fun reapplyUnlessInstalling(): Boolean {
        val installing = try {
            installInProgress()
        } catch (e: StoreUnreadableException) {
            false
        }
        return !installing && PolicyManager(dpm, settings, clock).applyProtections()
    }

    /** Puts the restriction back if a lift is recorded and its install was abandoned. Returns whether it did. */
    fun recoverIfAbandoned(): Boolean {
        val liftedAt = settings.installRestrictionLiftedAt
        if (liftedAt == 0L) return false
        if (recent(liftedAt) && hasActiveSession()) return false
        restore()
        return true
    }

    /** A clock set back before the lift counts as stale. */
    private fun recent(liftedAt: Long) = clock.nowMillis() - liftedAt in 0 until STALE_MILLIS

    companion object {
        /** An install takes seconds; after this long the lift is put back even if a session still exists. */
        const val STALE_MILLIS = 5 * 60 * 1000L
    }
}
