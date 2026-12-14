package org.novrin.parent

import java.net.URI

/** The parent website's address and sections. Kept free of Android so it is unit-tested on the JVM. */
object Links {
    const val SITE_HOST = "novrin-parent.vercel.app"
    const val HOME_URL = "https://$SITE_HOST/"

    /** True for https pages of the site itself: the only links another app may open this app with. */
    fun isSite(url: String): Boolean = httpsHost(url) == SITE_HOST

    /** The bottom-navigation tab for a site link (such as one opened from an email), Home when none matches. */
    fun tabFor(url: String): Tab {
        if (!isSite(url)) return Tab.HOME
        val path = runCatching { URI(url).path }.getOrNull().orEmpty()
        return Tab.entries.firstOrNull { it != Tab.HOME && (path == it.path || path.startsWith(it.path + "/")) } ?: Tab.HOME
    }

    private fun httpsHost(url: String): String? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.rawUserInfo != null) return null
        if (uri.port != -1 && uri.port != 443) return null
        return uri.host?.lowercase()
    }
}

/** Bottom navigation, with each tab's page on the website. */
enum class Tab(val label: String, val path: String) {
    HOME("Home", "/"),
    CHILDREN("Children", "/children"),
    DEVICES("Devices", "/devices"),
    REQUESTS("Requests", "/requests"),
    MORE("More", "/more"),
    ;

    val siteUrl get() = "https://${Links.SITE_HOST}$path"
}
