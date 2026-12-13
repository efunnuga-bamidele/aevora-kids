package org.novrin.kids.policy

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.kids.update.Updater

class PackageChangeTest {
    private var evaluations = 0
    private var reapplies = 0
    private val errors = mutableListOf<String>()

    private fun packageAdded() = PackageChange.handle({ evaluations++ }, { reapplies++ }, { step, _ -> errors += step })

    @Test
    fun `a package added evaluates the data firewall and re-applies the controls`() {
        packageAdded()
        assertEquals(1, evaluations)
        assertEquals(1, reapplies)
        assertEquals(emptyList<String>(), errors)
    }

    @Test
    fun `a package added during a self-update re-applies once right after it, and still evaluates at once`() {
        assertTrue(Updater.unlessUpdating {
            packageAdded()
            packageAdded()
            assertEquals(2, evaluations)
            assertEquals(0, reapplies)
            true
        })
        assertEquals(1, reapplies)
        assertTrue(Updater.unlessUpdating { true }) // the lock was let go, and nothing runs again
        assertEquals(1, reapplies)
    }

    @Test
    fun `a failing step is reported and the other still runs`() {
        PackageChange.handle({ throw IllegalStateException("x") }, { reapplies++ }, { step, _ -> errors += step })
        PackageChange.handle({ evaluations++ }, { throw IllegalStateException("y") }, { step, _ -> errors += step })
        assertEquals(1, reapplies)
        assertEquals(1, evaluations)
        assertEquals(listOf("data firewall evaluation", "re-apply"), errors)
        assertTrue(Updater.unlessUpdating { true })
    }
}
