package org.novrin.parent

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.novrin.parent.update.Updater

/**
 * Novrin Parent: the parent website (https://novrin-parent.vercel.app) in the app's own WebView, so it needs no
 * particular browser. Site and sign-in pages load here; every other link opens in the user's browser.
 */
class MainActivity : Activity() {
    private companion object {
        const val TAG = "NovrinParent"
    }

    private var web: WebView? = null
    private lateinit var progress: ProgressBar
    private lateinit var errorView: View
    private lateinit var errorText: TextView
    private lateinit var retry: Button
    private lateinit var updater: Updater

    /** Pull down at the top of a page to reload it. */
    private var swipe: SwipeRefreshLayout? = null

    /** The page whose main-frame load failed; Retry loads it again. */
    private var failedUrl: String? = null

    /** Registered (Android 13+) only while the WebView can go back, so Back otherwise leaves the app as usual. */
    private var backCallback: Any? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        val root = findViewById<View>(R.id.root)
        progress = findViewById(R.id.progress)
        errorView = findViewById(R.id.error)
        errorText = findViewById(R.id.error_text)
        retry = findViewById(R.id.retry)
        applySystemBars(root)

        val webView = createWebView() ?: return
        web = webView
        val refresher = SwipeRefreshLayout(this).apply {
            // Only a pull at the very top of the page reloads; anywhere else it scrolls the page as usual.
            setOnChildScrollUpCallback { _, _ -> webView.scrollY > 0 || webView.canScrollVertically(-1) }
            setOnRefreshListener { webView.reload() }
            addView(webView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        swipe = refresher
        findViewById<FrameLayout>(R.id.web_container).addView(
            refresher, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        retry.setOnClickListener { retryLoad() }

        val linkUrl = siteLink(intent)
        when {
            linkUrl != null -> webView.loadUrl(linkUrl)
            savedInstanceState != null && webView.restoreState(savedInstanceState) != null -> Unit
            else -> webView.loadUrl(Links.HOME_URL)
        }

        updater = Updater(this)
        updater.checkOnLaunch()
    }

    /**
     * The WebView, or null after showing a message if Android System WebView is missing, disabled or updating:
     * creating one then throws instead of returning.
     */
    private fun createWebView(): WebView? {
        val webView = try {
            WebView(this).also { configure(it) }
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            Log.e(TAG, "WebView unavailable", e)
            showMessage(getString(R.string.webview_missing), retryable = false)
            return null
        }
        return webView
    }

    private fun configure(webView: WebView) {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
        }
        CookieManager.getInstance().setAcceptCookie(true)
        webView.webViewClient = Client()
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
            }
        }
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (!request.isForMainFrame) return false
            val url = request.url.toString()
            if (Links.opensInApp(url)) return false
            openInBrowser(request.url)
            return true
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            failedUrl = null
        }

        override fun onPageFinished(view: WebView, url: String?) {
            swipe?.isRefreshing = false
            if (failedUrl == null) {
                errorView.visibility = View.GONE
                view.visibility = View.VISIBLE
            }
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) swipe?.isRefreshing = false
            if (!request.isForMainFrame) return
            failedUrl = request.url.toString()
            view.visibility = View.INVISIBLE
            showMessage(getString(R.string.offline), retryable = true)
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
            updateBackCallback()
        }
    }

    private fun showMessage(text: String, retryable: Boolean) {
        errorText.text = text
        retry.visibility = if (retryable) View.VISIBLE else View.GONE
        progress.visibility = View.GONE
        errorView.visibility = View.VISIBLE
    }

    private fun retryLoad() {
        val webView = web ?: return
        errorView.visibility = View.GONE
        webView.loadUrl(failedUrl ?: webView.url ?: Links.HOME_URL)
    }

    private fun openInBrowser(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No app opens $uri", e)
        }
    }

    /** The site URL a VIEW intent carries (such as the email sign-in link to /auth/callback), else null. */
    private fun siteLink(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_VIEW) return null
        return intent.dataString?.takeIf { Links.isSite(it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val url = siteLink(intent) ?: return
        val webView = web ?: return
        errorView.visibility = View.GONE
        webView.loadUrl(url)
    }

    override fun onResume() {
        super.onResume()
        web?.onResume()
        if (::updater.isInitialized) updater.onResume()
    }

    override fun onPause() {
        web?.onPause()
        if (web != null) CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web?.saveState(outState)
    }

    override fun onDestroy() {
        if (::updater.isInitialized) updater.cancel()
        web?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            it.destroy()
        }
        web = null
        super.onDestroy()
    }

    // Back: through the WebView's history first, then out of the app. Android 13+ uses OnBackInvokedCallback
    // (android:enableOnBackInvokedCallback in the manifest); older versions call onBackPressed.
    private fun updateBackCallback() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val canGoBack = web?.canGoBack() == true
        val registered = backCallback as OnBackInvokedCallback?
        if (canGoBack && registered == null) {
            val callback = OnBackInvokedCallback { goBack() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
            backCallback = callback
        } else if (!canGoBack && registered != null) {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(registered)
            backCallback = null
        }
    }

    private fun goBack() {
        val webView = web ?: return
        errorView.visibility = View.GONE
        webView.goBack()
        updateBackCallback()
    }

    @Deprecated("Android 12 and older; Android 13+ uses OnBackInvokedCallback")
    override fun onBackPressed() {
        if (web?.canGoBack() == true) goBack() else super.onBackPressed()
    }

    /**
     * White status and navigation bars with dark icons. The window is drawn edge to edge (Android 15+ always does
     * for this target SDK), so the root view is padded by the system bars and the keyboard.
     */
    private fun applySystemBars(root: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(light, light)
        }
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
                WindowInsets.CONSUMED
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(
                    insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom,
                )
                @Suppress("DEPRECATION")
                insets.consumeSystemWindowInsets()
            }
        }
    }
}
