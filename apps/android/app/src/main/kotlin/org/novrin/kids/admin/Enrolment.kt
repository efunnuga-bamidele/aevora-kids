package org.novrin.kids.admin

import org.novrin.kids.store.EnrolmentState
import org.novrin.kids.store.Settings
import org.novrin.kids.sync.Enroller

/**
 * First-run value carried in the QR code's admin extras bundle
 * (`android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE`, see docs/ANDROID_PROVISIONING.md): only the one-time
 * setup code. Secrets and parent numbers come from the enrolment response (docs/specs/DEVICE_SYNC.md section 1).
 */
object Enrolment {
    const val ENROL_CODE = "novrin.enrol_code"

    /**
     * Keeps a well-formed setup code for the sync worker to redeem. Returns true if one was kept.
     *
     * First enrolment wins: once the phone is enrolled, or if the store cannot be read, the code is ignored,
     * so nobody can swap in their own family. Re-enrolment needs a factory reset.
     */
    fun import(extra: (String) -> String?, settings: Settings): Boolean {
        if (settings.enrolmentState != EnrolmentState.NOT_ENROLLED) return false
        val code = extra(ENROL_CODE)?.let(Enroller::normaliseCode) ?: return false
        settings.pendingEnrolCode = code
        return true
    }
}
