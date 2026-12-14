package org.novrin.parent

import java.io.File

/**
 * Novrin Parent used to be a WebView shell around the website. Its WebView data (app_webview: cookies, including the
 * site's live Supabase refresh token, and storage) is left behind on phones that updated; this app never uses it.
 */
object OldWebView {
    /** Deletes [dataDir]/app_webview once; a marker in [noBackupDir] remembers it was done. */
    fun clearOnce(dataDir: File, noBackupDir: File) {
        val done = File(noBackupDir, "old_webview_cleared")
        if (done.exists()) return
        val old = File(dataDir, "app_webview")
        if (old.exists() && !old.deleteRecursively()) return
        noBackupDir.mkdirs()
        done.createNewFile()
    }
}
