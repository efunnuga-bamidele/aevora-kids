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

    @Test fun `open Add from a child's page, then cancel Add: back on the Children tab`() {
        val nav = AddDeviceNav()
        assertEquals(Tab.DEVICES, nav.openAdd(Tab.CHILDREN))
        assertEquals(Tab.CHILDREN, nav.leave(Tab.DEVICES))
    }

    @Test fun `open Add from a child's page, open the new device, close it: back on the Children tab, and only once`() {
        val nav = AddDeviceNav()
        nav.openAdd(Tab.CHILDREN)
        assertEquals(Tab.CHILDREN, nav.leave(Tab.DEVICES))
        assertEquals(Tab.DEVICES, nav.leave(Tab.DEVICES))
    }

    @Test fun `open Add from the Devices tab, then back: still the Devices tab`() {
        val nav = AddDeviceNav()
        assertEquals(Tab.DEVICES, nav.openAdd(Tab.DEVICES))
        assertEquals(Tab.DEVICES, nav.leave(Tab.DEVICES))
    }

    @Test fun `choosing a tab forgets where Add was opened from`() {
        val nav = AddDeviceNav()
        nav.openAdd(Tab.CHILDREN)
        assertEquals(Tab.HOME, nav.select(Tab.HOME))
        assertEquals(Tab.HOME, nav.leave(Tab.HOME))
        nav.openAdd(Tab.CHILDREN)
        nav.select(Tab.DEVICES)
        assertEquals(Tab.DEVICES, nav.leave(Tab.DEVICES))
    }

    @Test fun `a second Add opened from another tab replaces the first one's return`() {
        val nav = AddDeviceNav()
        nav.openAdd(Tab.CHILDREN)
        nav.openAdd(Tab.HOME)
        assertEquals(Tab.HOME, nav.leave(Tab.DEVICES))
    }
}
