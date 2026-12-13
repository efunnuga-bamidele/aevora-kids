package org.novrin.parent

import java.net.URI

/** Where the app's WebView may go. Kept free of Android so it is unit-tested on the JVM. */
object Links {
    const val SITE_HOST = "novrin-parent.vercel.app"
    const val HOME_URL = "https://$SITE_HOST/"

    /** Sign-in pages of the site's Supabase project. */
    private const val AUTH_HOST = "thvgyskqesvrnzcjzviw.supabase.co"

    /** True for https pages of the site or its Supabase project: these load in the app, everything else in a browser. */
    fun opensInApp(url: String): Boolean = httpsHost(url).let { it == SITE_HOST || it == AUTH_HOST }

    /** True for https pages of the site itself: the only links another app may make this app load. */
    fun isSite(url: String): Boolean = httpsHost(url) == SITE_HOST

    private fun httpsHost(url: String): String? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.rawUserInfo != null) return null
        if (uri.port != -1 && uri.port != 443) return null
        return uri.host?.lowercase()
    }
}
