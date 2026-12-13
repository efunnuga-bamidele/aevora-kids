package org.aevora.kids.update

import org.aevora.kids.policy.DevicePolicyGateway
import org.aevora.kids.policy.Protection

/**
 * DISALLOW_INSTALL_APPS ([Protection.INSTALL_APPS]) also stops the Device Owner's own installs, so the update lifts
 * it for the install session and puts it back when the install ends. After a successful update the new version's
 * MY_PACKAGE_REPLACED re-applies every protection as well (policy.ReapplyReceiver).
 */
class InstallRestriction(private val dpm: DevicePolicyGateway) {
    /** Clears the restriction if it is set. Returns whether it was set, for [restore]. */
    fun lift(): Boolean {
        val wasSet = Protection.INSTALL_APPS.restriction in dpm.userRestrictions()
        if (wasSet) dpm.clearUserRestriction(Protection.INSTALL_APPS.restriction)
        return wasSet
    }

    fun restore(wasSet: Boolean) {
        if (wasSet && dpm.isDeviceOwner) dpm.addUserRestriction(Protection.INSTALL_APPS.restriction)
    }
}
