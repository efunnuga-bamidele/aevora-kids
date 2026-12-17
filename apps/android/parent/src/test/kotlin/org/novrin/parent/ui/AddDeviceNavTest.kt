package org.novrin.parent.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.novrin.parent.Tab

class AddDeviceNavTest {
    @Test fun `back from Add a device opened on a child's page returns to Children, where the child's page still is`() {
        val returnTo = addDeviceReturnTab(Tab.CHILDREN)
        assertEquals(Tab.CHILDREN, returnTo)
        assertEquals(Tab.CHILDREN, backFromAddDevice(Tab.DEVICES, returnTo))
    }

    @Test fun `Add a device opened on the Devices tab stays on Devices`() {
        assertNull(addDeviceReturnTab(Tab.DEVICES))
        assertEquals(Tab.DEVICES, backFromAddDevice(Tab.DEVICES, null))
    }
}
