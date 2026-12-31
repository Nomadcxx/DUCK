package io.github.nomadcxx.duck

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okhttp3.OkHttpClient

class MainActivity : ComponentActivity() {
    private val model: DuckModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) receive(intent)
        SingletonImageLoader.setSafe { context ->
            // Redirects are off for the same reason as in Api: they would carry the key along.
            ImageLoader.Builder(context).components { add(OkHttpNetworkFetcherFactory(OkHttpClient.Builder().followRedirects(false).build())) }.build()
        }
        setContent {
            val dark = model.theme == "dark" || model.theme != "light" && androidx.compose.foundation.isSystemInDarkTheme()
            // The clock and battery have to stay readable when DUCK's theme is not the phone's.
            androidx.compose.runtime.LaunchedEffect(dark) { androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).run { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark } }
            // Keeps the lists out of the recent apps picture while DUCK is locked.
            androidx.compose.runtime.LaunchedEffect(model.lock) { if (model.lock) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
            DuckTheme(model.theme) { if (model.locked) Locked { model.locked = false } else DuckApp(model) }
        }
    }

    private var leftAt = 0L
    override fun onStop() { super.onStop(); leftAt = android.os.SystemClock.elapsedRealtime(); refreshWidgets(this) }
    override fun onStart() {
        super.onStart()
        // A minute away is allowed, so fetching a link from another app does not ask again.
        if (model.lock && leftAt > 0 && android.os.SystemClock.elapsedRealtime() - leftAt > 60_000) model.locked = true
        syncAlertSchedule(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    private fun receive(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW && intent.scheme.equals("duck", ignoreCase = true)) {
            val dest = parseDeepLink(intent.dataString)
            if (dest != null) model.pendingLink = PendingLink(dest)
            else model.notice = Notice("DUCK does not recognise that link.")
            return
        }
        if (intent.scheme in setOf("magnet", "http", "https")) { model.incoming = Incoming(link = intent.dataString.orEmpty()); return }
        val files = when (intent.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return
        }
        if (files.isNotEmpty()) { model.receive(files); return }
        val link = Regex("(https?://|magnet:\\?)\\S+").find(intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty())?.value
        if (link != null) model.incoming = Incoming(link = link) else model.notice = Notice("There is no link in what was shared.")
    }
}
