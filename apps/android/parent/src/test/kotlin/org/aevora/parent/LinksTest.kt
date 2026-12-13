package org.aevora.parent

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LinksTest {
    @Test
    fun `the site and its Supabase project stay in the app`() {
        assertTrue(Links.opensInApp("https://aevora-parent.vercel.app/"))
        assertTrue(Links.opensInApp("https://aevora-parent.vercel.app/auth/callback?code=abc"))
        assertTrue(Links.opensInApp("https://AEVORA-PARENT.vercel.app/dashboard"))
        assertTrue(Links.opensInApp("https://thvgyskqesvrnzcjzviw.supabase.co/auth/v1/verify?token=x"))
    }

    @Test
    fun `other sites, plain http and look-alike hosts open in the browser`() {
        for (url in listOf(
            "http://aevora-parent.vercel.app/",
            "https://github.com/efunnuga-bamidele/aevora-kids/releases",
            "https://aevora-parent.vercel.app.evil.example/",
            "https://evil.example/?https://aevora-parent.vercel.app/",
            "https://aevora-parent.vercel.app@evil.example/",
            "https://aevora-parent.vercel.app:8443/",
            "https://other.supabase.co/",
            "mailto:someone@example.com",
            "not a url",
        )) {
            assertFalse(Links.opensInApp(url), url)
        }
    }

    @Test
    fun `only site links may be opened from other apps`() {
        assertTrue(Links.isSite("https://aevora-parent.vercel.app/auth/callback?code=abc"))
        assertFalse(Links.isSite("https://thvgyskqesvrnzcjzviw.supabase.co/auth/v1/verify"))
        assertFalse(Links.isSite("http://aevora-parent.vercel.app/"))
    }
}
