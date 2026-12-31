package io.github.nomadcxx.duck

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Speed and what is left, on the home screen. No titles, because anyone holding the phone can read it. */
class Widget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == REFRESH) refresh(context)
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = refresh(context)

    private fun refresh(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, Widget::class.java))
        if (ids.isEmpty()) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // Android gives a widget ten seconds.
                // By itself, because a request on its way cannot be cut short.
                val looking = CoroutineScope(Dispatchers.IO).async { look(Store(context)) }
                val (big, small) = withTimeoutOrNull(8500) { looking.await() } ?: ("No answer" to "Tap to try again")
                manager.updateAppWidget(ids, RemoteViews(context.packageName, R.layout.widget).apply {
                    setTextViewText(R.id.big, big); setTextViewText(R.id.small, small)
                    setOnClickPendingIntent(R.id.widget, PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
                    setOnClickPendingIntent(R.id.again, PendingIntent.getBroadcast(context, 1, Intent(context, Widget::class.java).setAction(REFRESH), PendingIntent.FLAG_IMMUTABLE))
                })
            } finally { pending.finish() }
        }
    }

    companion object {
        const val REFRESH = "io.github.nomadcxx.duck.REFRESH"
        fun refresh(context: Context) = context.sendBroadcast(Intent(context, Widget::class.java).setAction(REFRESH))
    }
}

private suspend fun look(store: Store): Pair<String, String> = coroutineScope {
    val nzb = store.load(Kind.NZBduck)?.let { c -> async { runCatching { Api(c).queue() }.getOrNull() } }
    val tor = store.load(Kind.QBittorrent)?.let { c -> async { runCatching { Api(c, Kind.QBittorrent).torrents("downloading") }.getOrNull() } }
    if (nzb == null && tor == null) return@coroutineScope "DUCK" to "Connect a downloader"
    val q = nzb?.await(); val t = tor?.await()
    if (q == null && t == null) return@coroutineScope "No answer" to "Tap to try again"
    summary(q, t.orEmpty())
}

/** The widget's two lines. */
fun summary(q: Queue?, torrents: List<Torrent>): Pair<String, String> {
    val going = q?.items.orEmpty().filter { it.state != "held" }; val moving = torrents.filter { !it.stopped && !it.broken }
    val speed = (q?.speed ?: 0) + moving.sumOf { it.dlspeed }
    val n = going.size + moving.size
    val left = going.sumOf { it.remainingBytes } + moving.sumOf { it.left }
    return (if (q?.paused == true && speed == 0L) "Paused" else if (speed > 0) "${size(speed)}/s" else if (n == 0) "All done" else "Waiting") to if (n == 0) "Nothing in the queue" else "${count(n)}, ${size(left)} left"
}
