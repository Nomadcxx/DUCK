package io.github.nomadcxx.duck

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okhttp3.Interceptor

private val SAFE_PUBLIC_IMAGE_HEADERS = setOf(
    "accept",
    "accept-encoding",
    "accept-language",
    "user-agent",
    "if-none-match",
    "if-modified-since",
    "cache-control",
    "pragma",
    "range",
)

private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

/**
 * Follows HTTPS redirects to public hosts ONLY for unauthenticated image requests (e.g. audiobook/TMDB CDN covers).
 * Any request carrying API keys, cookies, Authorization, or custom reverse-proxy headers never follows redirects.
 */
private val safePublicImageRedirects = Interceptor { chain ->
    var req = chain.request()
    var res = chain.proceed(req)
    val unauthenticated = req.url.isHttps &&
        !isLocalOrPrivateHost(req.url.host) &&
        req.headers.names().all { it.lowercase() in SAFE_PUBLIC_IMAGE_HEADERS }
    if (!unauthenticated) return@Interceptor res

    var hops = 0
    while (res.code in REDIRECT_CODES && hops < 4) {
        val location = res.header("Location") ?: break
        val target = req.url.resolve(location) ?: break
        if (!target.isHttps || isLocalOrPrivateHost(target.host)) break
        res.close()
        req = req.newBuilder().url(target).build()
        res = chain.proceed(req)
        hops++
    }
    res
}

class MainActivity : ComponentActivity() {
    private val model: DuckModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Apply FLAG_SECURE synchronously before first frame so recents snapshots never capture locked content.
        if (model.lock) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (savedInstanceState == null) receive(intent)
        SingletonImageLoader.setSafe { context ->
            val client = SharedHttp.base.newBuilder()
                .addInterceptor(safePublicImageRedirects)
                .build()
            ImageLoader.Builder(context).components { add(OkHttpNetworkFetcherFactory(client)) }.build()
        }
        setContent {
            val dark = model.theme == "dark" || model.theme != "light" && androidx.compose.foundation.isSystemInDarkTheme()
            // The clock and battery have to stay readable when DUCK's theme is not the phone's.
            androidx.compose.runtime.LaunchedEffect(dark) { androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).run { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark } }
            // Keeps the lists out of the recent apps picture while DUCK is locked.
            androidx.compose.runtime.LaunchedEffect(model.lock) { if (model.lock) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
            DuckTheme(model.theme) { if (model.locked) Locked { model.locked = false } else DuckApp(model) }
        }
    }

    override fun onStop() {
        super.onStop()
        model.leftAt = SystemClock.elapsedRealtime()
        refreshWidgets(this)
    }

    override fun onStart() {
        super.onStart()
        // A minute away is allowed, so fetching a link from another app does not ask again.
        if (model.lock && model.leftAt > 0 && SystemClock.elapsedRealtime() - model.leftAt > 60_000) model.locked = true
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
        if (intent.scheme?.lowercase() in setOf("magnet", "http", "https")) { model.incoming = Incoming(link = intent.dataString.orEmpty()); return }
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
