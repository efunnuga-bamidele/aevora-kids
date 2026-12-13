package org.novrin.kids.policy

import org.novrin.kids.update.Updater

/**
 * What an installed or updated package triggers: a data-firewall evaluation, so a new app gets no mobile data it should
 * not have until the next one, and a re-apply of the controls, so a banned package is hidden at once. A re-apply that
 * finds a self-update running is run once right after it ([Updater.nowOrAfterUpdate]), not dropped.
 */
object PackageChange {
    fun handle(
        evaluateFirewall: () -> Unit,
        /** Called holding the update lock. */
        reapply: () -> Unit,
        onError: (step: String, e: RuntimeException) -> Unit,
    ) {
        try { evaluateFirewall() } catch (e: RuntimeException) { onError("data firewall evaluation", e) }
        Updater.nowOrAfterUpdate {
            try { reapply() } catch (e: RuntimeException) { onError("re-apply", e) }
        }
    }
}
