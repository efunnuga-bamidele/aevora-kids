package org.novrin.parent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LinksTest {
    @Test
    fun `only site links may be opened from other apps`() {
        assertTrue(Links.isSite("https://novrin-parent.vercel.app/auth/callback?code=abc"))
        assertTrue(Links.isSite("https://NOVRIN-PARENT.vercel.app/devices"))
        for (url in listOf(
            "http://novrin-parent.vercel.app/",
            "https://thvgyskqesvrnzcjzviw.supabase.co/auth/v1/verify",
            "https://novrin-parent.vercel.app.evil.example/",
            "https://novrin-parent.vercel.app@evil.example/",
            "https://novrin-parent.vercel.app:8443/",
            "not a url",
        )) {
            assertFalse(Links.isSite(url), url)
        }
    }

    @Test
    fun `site links open their tab, anything else Home`() {
        assertEquals(Tab.DEVICES, Links.tabFor("https://novrin-parent.vercel.app/devices/123"))
        assertEquals(Tab.REQUESTS, Links.tabFor("https://novrin-parent.vercel.app/requests"))
        assertEquals(Tab.HOME, Links.tabFor("https://novrin-parent.vercel.app/devicesx"))
        assertEquals(Tab.HOME, Links.tabFor("https://novrin-parent.vercel.app/auth/callback?code=abc"))
        assertEquals(Tab.HOME, Links.tabFor("https://evil.example/devices"))
        assertEquals("https://novrin-parent.vercel.app/children", Tab.CHILDREN.siteUrl)
    }
}
