package org.novrin.parent

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import org.novrin.parent.ui.AppViewModel
import org.novrin.parent.ui.NovrinApp
import org.novrin.parent.ui.NovrinTheme
import org.novrin.parent.notify.RequestsWorker
import org.novrin.parent.update.Updater

/** Novrin Parent: the native app (docs/specs/PARENT_NATIVE.md). A link to the website opens its tab here. */
class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()
    private lateinit var updater: Updater

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) openLink(intent)
        setContent { NovrinTheme { NovrinApp(vm) } }
        updater = Updater(this)
        updater.checkOnLaunch()
        RequestsWorker.schedule(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openLink(intent)
    }

    private fun openLink(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val url = intent.dataString ?: return
        if (Links.isSite(url)) vm.select(Links.tabFor(url))
    }

    override fun onResume() {
        super.onResume()
        updater.onResume()
    }

    override fun onDestroy() {
        updater.cancel()
        super.onDestroy()
    }
}
