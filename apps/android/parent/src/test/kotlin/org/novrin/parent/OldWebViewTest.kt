package org.novrin.parent

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class OldWebViewTest {
    @TempDir lateinit var dir: File

    @Test fun `the old WebView shell's data is deleted once, and other data is left alone`() {
        val data = File(dir, "data").apply { mkdirs() }
        val noBackup = File(data, "no_backup")
        File(data, "app_webview/Default").mkdirs()
        File(data, "app_webview/Default/Cookies").writeText("sb-refresh-token")
        File(data, "files").mkdirs()

        OldWebView.clearOnce(data, noBackup)
        assertFalse(File(data, "app_webview").exists())
        assertTrue(File(data, "files").exists())

        // Done once: a later app_webview (made by something else) is not touched.
        File(data, "app_webview").mkdirs()
        OldWebView.clearOnce(data, noBackup)
        assertTrue(File(data, "app_webview").exists())
    }
}
