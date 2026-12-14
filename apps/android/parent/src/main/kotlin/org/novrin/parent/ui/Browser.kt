package org.novrin.parent.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import android.widget.Toast

/**
 * Opens [url] in a web browser. This app handles the website's own links (the verified app link in the manifest),
 * so a plain VIEW intent for the site would come straight back here: the intent is aimed at a browser package.
 */
fun openInBrowser(context: Context, url: String) {
    val pm = context.packageManager
    val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/")).addCategory(Intent.CATEGORY_BROWSABLE)
    val default = pm.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    val browser = default?.takeIf { it != context.packageName && it != "android" }
        ?: pm.queryIntentActivities(probe, 0).map { it.activityInfo.packageName }.firstOrNull { it != context.packageName }
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
    if (browser != null) intent.setPackage(browser)
    try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: ActivityNotFoundException) {
        Log.w("NovrinParent", "No browser for the website", e)
        Toast.makeText(context, "Install a web browser to open ${Uri.parse(url).host}.", Toast.LENGTH_LONG).show()
    }
}
