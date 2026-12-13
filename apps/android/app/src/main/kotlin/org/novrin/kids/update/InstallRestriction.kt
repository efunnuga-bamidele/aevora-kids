package org.novrin.kids.update

import org.novrin.kids.policy.DevicePolicyGateway
import org.novrin.kids.policy.PolicyManager
import org.novrin.kids.policy.Protection
import org.novrin.kids.store.Settings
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
    }

    /** Re-applies every protection from [Settings] and clears the record. */
    fun restore() {
        PolicyManager(dpm, settings, clock).applyProtections()
        settings.installRestrictionLiftedAt = 0L
    }

    /** An install lifted the restriction and its session is still going. */
    fun installInProgress(): Boolean = settings.installRestrictionLiftedAt != 0L && hasActiveSession()

    /** Puts the restriction back if a lift is recorded and its install was abandoned. Returns whether it did. */
    fun recoverIfAbandoned(): Boolean {
        val liftedAt = settings.installRestrictionLiftedAt
        if (liftedAt == 0L) return false
        // A clock set back before the lift counts as stale.
        val recent = clock.nowMillis() - liftedAt in 0 until STALE_MILLIS
        if (recent && hasActiveSession()) return false
        restore()
        return true
    }

    companion object {
        /** An install takes seconds; after this long the lift is put back even if a session still exists. */
        const val STALE_MILLIS = 5 * 60 * 1000L
    }
}
