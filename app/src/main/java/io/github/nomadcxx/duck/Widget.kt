package io.github.nomadcxx.duck

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.TransactionTooLargeException
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.core.graphics.scale
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Runs a widget read/action without swallowing coroutine [kotlinx.coroutines.CancellationException]. */
private suspend inline fun <T> widgetCall(block: suspend () -> T): T? = try {
    block()
} catch (_: Refused) {
    null
} catch (_: Unreachable) {
    null
} catch (_: AddressProblem) {
    null
} catch (_: IOException) {
    null
} catch (_: SerializationException) {
    null
} catch (_: IllegalArgumentException) {
    null
}

/** Speed, active queue and pause/resume controls on the home screen. */
class Widget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            REFRESH -> refresh(context)
            TOGGLE_PAUSE -> togglePause(context)
        }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = refresh(context)

    private fun refresh(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, Widget::class.java))
        if (ids.isEmpty()) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val state = withTimeoutOrNull(8500) { lookDownloads(Store(context)) }
                    ?: DownloadWidgetState("No answer", "Tap to try again", emptyText = "Could not reach your downloader")
                manager.updateAppWidget(ids, buildDownloadViews(context, state))
            } finally {
                pending.finish()
            }
        }
    }

    private fun togglePause(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, Widget::class.java))
        if (ids.isEmpty()) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val store = Store(context)
                // Refuse home-screen queue mutation when screen lock is enabled; just refresh views.
                if (store.lock) {
                    val state = withTimeoutOrNull(7500) { lookDownloads(store) }
                        ?: DownloadWidgetState("No answer", "Tap to try again", emptyText = "Could not reach your downloader")
                    manager.updateAppWidget(ids, buildDownloadViews(context, state))
                    return@launch
                }
                val state = withTimeoutOrNull(8000) {
                    withTimeoutOrNull(4000) {
                        var toggledNzb = false
                        val nzb = store.load(Kind.NZBduck)
                        if (nzb != null) {
                            val api = Api(nzb, Kind.NZBduck)
                            val q = widgetCall { api.queue() }
                            if (q != null && (q.paused || q.items.orEmpty().isNotEmpty())) {
                                widgetCall { api.change("POST", if (q.paused) "queue/resume" else "queue/pause") }
                                toggledNzb = true
                            }
                        }
                        if (!toggledNzb) {
                            store.load(Kind.QBittorrent)?.let { c ->
                                val api = Api(c, Kind.QBittorrent)
                                val all = widgetCall { api.torrents() }.orEmpty()
                                val running = all.filter { !it.stopped && !it.done && !it.broken }
                                val paused = all.filter { it.stopped && !it.done && !it.broken }
                                if (running.isNotEmpty()) widgetCall { api.torrents("stop", running) }
                                else if (paused.isNotEmpty()) widgetCall { api.torrents("start", paused) }
                            }
                        }
                    }
                    lookDownloads(store)
                } ?: DownloadWidgetState("No answer", "Tap to try again", emptyText = "Could not reach your downloader")
                manager.updateAppWidget(ids, buildDownloadViews(context, state))
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val REFRESH = "io.github.nomadcxx.duck.REFRESH"
        const val TOGGLE_PAUSE = "io.github.nomadcxx.duck.TOGGLE_PAUSE"
        fun refresh(context: Context) = context.sendBroadcast(Intent(context, Widget::class.java).setAction(REFRESH))
    }
}

/** Scrollable upcoming episodes and movies with posters, titles, air times and tap-to-open. */
class UpcomingWidget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == REFRESH) refresh(context)
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = refresh(context)

    private fun refresh(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, UpcomingWidget::class.java))
        if (ids.isEmpty()) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val store = Store(context)
                val (state, posters) = withTimeoutOrNull(8500) { lookUpcoming(context, store) }
                    ?: (upcomingSummary(emptyList(), LocalDate.now(), store.widgets, store.lock, connected = true, answered = false) to emptyMap())
                try {
                    manager.updateAppWidget(ids, buildUpcomingViews(context, state, posters))
                } catch (e: RuntimeException) {
                    if (e.cause is TransactionTooLargeException) {
                        manager.updateAppWidget(ids, buildUpcomingViews(context, state, emptyMap()))
                    } else throw e
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val REFRESH = "io.github.nomadcxx.duck.REFRESH_UPCOMING"
        fun refresh(context: Context) = context.sendBroadcast(Intent(context, UpcomingWidget::class.java).setAction(REFRESH))
    }
}

fun refreshWidgets(context: Context) {
    Widget.refresh(context)
    UpcomingWidget.refresh(context)
}

/** Wipes cached widget posters (e.g. when forgetting a service or enabling app lock). */
fun clearWidgetPosterCache(context: Context) {
    try { File(context.cacheDir, "widget_posters").deleteRecursively() } catch (_: SecurityException) {}
}

data class DownloadRow(
    val id: String,
    val kind: Kind,
    val title: String,
    val status: String,
    val right: String,
    val percent: Int,
    val bad: Boolean,
    val link: String,
)

data class DownloadWidgetState(
    val big: String,
    val small: String,
    val extra: String = "",
    val rows: List<DownloadRow> = emptyList(),
    val emptyText: String = "",
    val paused: Boolean = false,
    val canTogglePause: Boolean = false,
    val primaryLink: String = "duck://usenet",
)

data class UpcomingRow(
    val id: Long,
    val kind: Kind,
    val title: String,
    val subtitle: String,
    val whenText: String,
    val badge: String,
    val badgeTone: String,
    val link: String,
)

data class UpcomingWidgetState(
    val headline: String,
    val compactTitle: String,
    val compactDetail: String,
    val countLabel: String,
    val rows: List<UpcomingRow> = emptyList(),
    val emptyText: String = "",
    val footer: String = "",
    val primaryItem: UpcomingRow? = null,
    val showPosters: Boolean = true,
)

private fun linkIntent(context: Context, code: Int, url: String) = PendingIntent.getActivity(
    context,
    code,
    Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(url.toUri()),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
)

/** Explicit mutable template required on API 34+ for RemoteViews collection item fill-in intents. */
private fun listTemplateIntent(context: Context, code: Int) = PendingIntent.getActivity(
    context,
    code,
    Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
)

private fun broadcastIntent(context: Context, code: Int, target: Class<*>, action: String) = PendingIntent.getBroadcast(
    context,
    code,
    Intent(context, target).setAction(action),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
)

/** The most the glass can be seen through, so there is always something behind the words. */
const val MAX_CLEAR = 80

/** Android gives widgets no blur, so the glass is a tint the wallpaper shows through. */
private fun RemoteViews.glass(context: Context) =
    setInt(R.id.glass, "setImageAlpha", 255 * (100 - Store(context).widgets.clear.coerceIn(0, MAX_CLEAR)) / 100)

/** Keeps the icon that stands in for a poster small, where a picture would fill the space. Sizes in dp. */
private fun RemoteViews.standIn(context: Context, icon: Boolean, side: Int, end: Int) {
    val dp = if (icon) context.resources.displayMetrics.density else 0f
    val x = (side * dp).toInt()
    val y = (end * dp).toInt()
    setViewPadding(R.id.poster, x, y, x, y)
}

private fun buildDownloadViews(context: Context, state: DownloadWidgetState): RemoteViews {
    val open = linkIntent(context, 10, state.primaryLink)
    val again = broadcastIntent(context, 11, Widget::class.java, Widget.REFRESH)
    val toggle = broadcastIntent(context, 12, Widget::class.java, Widget.TOGGLE_PAUSE)

    val compact = RemoteViews(context.packageName, R.layout.widget).apply {
        glass(context)
        setTextViewText(R.id.big, state.big)
        setTextViewText(R.id.small, state.small)
        setViewVisibility(R.id.toggle_pause, if (state.canTogglePause) View.VISIBLE else View.GONE)
        setImageViewResource(R.id.toggle_pause, if (state.paused) R.drawable.ic_widget_play else R.drawable.ic_widget_pause)
        setOnClickPendingIntent(R.id.widget, open)
        setOnClickPendingIntent(R.id.toggle_pause, toggle)
        setOnClickPendingIntent(R.id.again, again)
    }

    val expanded = RemoteViews(context.packageName, R.layout.widget_downloads_tall).apply {
        glass(context)
        setTextViewText(R.id.big, state.big)
        setTextViewText(R.id.small, if (state.extra.isNotEmpty()) state.extra else state.small)
        setViewVisibility(R.id.toggle_pause, if (state.canTogglePause) View.VISIBLE else View.GONE)
        setImageViewResource(R.id.toggle_pause, if (state.paused) R.drawable.ic_widget_play else R.drawable.ic_widget_pause)
        setOnClickPendingIntent(R.id.header, open)
        setOnClickPendingIntent(R.id.toggle_pause, toggle)
        setOnClickPendingIntent(R.id.again, again)

        if (state.rows.isEmpty()) {
            setViewVisibility(R.id.list, View.GONE)
            setViewVisibility(R.id.empty, View.VISIBLE)
            setTextViewText(R.id.empty, state.emptyText.ifEmpty { state.small })
            setOnClickPendingIntent(R.id.empty, open)
        } else {
            setViewVisibility(R.id.list, View.VISIBLE)
            setViewVisibility(R.id.empty, View.GONE)
            val items = RemoteViews.RemoteCollectionItems.Builder()
            state.rows.forEachIndexed { index, row ->
                val itemView = RemoteViews(context.packageName, R.layout.widget_download_row).apply {
                    setImageViewResource(R.id.accent, if (row.kind == Kind.NZBduck) R.drawable.widget_bar_usenet else R.drawable.widget_bar_torrent)
                    setTextViewText(R.id.title, row.title)
                    setTextViewText(R.id.right, row.right)
                    setProgressBar(R.id.progress, 100, row.percent.coerceIn(0, 100), false)
                    setTextViewText(R.id.status, row.status)
                    setColor(R.id.status, "setTextColor", if (row.bad) R.color.widget_bad_text else R.color.widget_text2)
                    setOnClickFillInIntent(R.id.row, Intent().setData(row.link.toUri()))
                }
                items.addItem(index.toLong(), itemView)
            }
            items.setHasStableIds(true).setViewTypeCount(1)
            setRemoteAdapter(R.id.list, items.build())
            setPendingIntentTemplate(R.id.list, listTemplateIntent(context, 13))
        }
    }

    return RemoteViews(mapOf(
        SizeF(180f, 56f) to compact,
        SizeF(240f, 110f) to expanded,
    ))
}

private fun buildUpcomingViews(context: Context, state: UpcomingWidgetState, posters: Map<String, Bitmap>): RemoteViews {
    val openCalendar = linkIntent(context, 20, "duck://calendar")
    val openPrimary = linkIntent(context, 22, state.primaryItem?.link ?: "duck://calendar")
    val again = broadcastIntent(context, 21, UpcomingWidget::class.java, UpcomingWidget.REFRESH)

    val compact = RemoteViews(context.packageName, R.layout.widget_upcoming_compact).apply {
        glass(context)
        setTextViewText(R.id.big, state.compactTitle)
        setTextViewText(R.id.small, state.compactDetail)
        val lead = state.primaryItem
        val bmp = lead?.let { posters[posterKey(it.kind, it.id)] }
        if (bmp != null) {
            setImageViewBitmap(R.id.poster, bmp)
        } else if (lead != null && state.showPosters) {
            setImageViewResource(R.id.poster, if (lead.kind == Kind.Sonarr) R.drawable.ic_widget_tv else R.drawable.ic_widget_film)
        } else {
            setImageViewResource(R.id.poster, R.drawable.duck)
        }
        standIn(context, bmp == null && lead != null && state.showPosters, 6, 13)
        setOnClickPendingIntent(R.id.widget, openPrimary)
        setOnClickPendingIntent(R.id.again, again)
    }

    val expanded = RemoteViews(context.packageName, R.layout.widget_upcoming).apply {
        glass(context)
        setTextViewText(R.id.big, state.headline)
        if (state.countLabel.isNotEmpty()) {
            setTextViewText(R.id.count_badge, state.countLabel)
            setViewVisibility(R.id.count_badge, View.VISIBLE)
        } else {
            setViewVisibility(R.id.count_badge, View.GONE)
        }
        setOnClickPendingIntent(R.id.header, openCalendar)
        setOnClickPendingIntent(R.id.again, again)

        if (state.rows.isEmpty()) {
            setViewVisibility(R.id.list, View.GONE)
            setViewVisibility(R.id.empty, View.VISIBLE)
            setTextViewText(R.id.empty, state.emptyText.ifEmpty { state.compactDetail })
            setOnClickPendingIntent(R.id.empty, openCalendar)
        } else {
            setViewVisibility(R.id.list, View.VISIBLE)
            setViewVisibility(R.id.empty, View.GONE)
            val items = RemoteViews.RemoteCollectionItems.Builder()
            state.rows.forEachIndexed { index, row ->
                val itemView = RemoteViews(context.packageName, R.layout.widget_upcoming_row).apply {
                    setImageViewResource(R.id.accent, if (row.kind == Kind.Sonarr) R.drawable.widget_bar_sonarr else R.drawable.widget_bar_radarr)
                    if (state.showPosters && row.id > 0) {
                        setViewVisibility(R.id.poster, View.VISIBLE)
                        val bmp = posters[posterKey(row.kind, row.id)]
                        if (bmp != null) setImageViewBitmap(R.id.poster, bmp)
                        else setImageViewResource(R.id.poster, if (row.kind == Kind.Sonarr) R.drawable.ic_widget_tv else R.drawable.ic_widget_film)
                        standIn(context, bmp == null, 20, 35)
                    } else {
                        setViewVisibility(R.id.poster, View.GONE)
                    }
                    setTextViewText(R.id.title, row.title)
                    setTextViewText(R.id.subtitle, row.subtitle)
                    setViewVisibility(R.id.subtitle, if (row.subtitle.isNotEmpty()) View.VISIBLE else View.GONE)
                    setTextViewText(R.id.when_text, row.whenText)
                    setViewVisibility(R.id.when_text, if (row.whenText.isNotEmpty()) View.VISIBLE else View.GONE)
                    if (row.badge.isNotEmpty()) {
                        setViewVisibility(R.id.badge, View.VISIBLE)
                        setTextViewText(R.id.badge, row.badge)
                        val (bg, fg) = when (row.badgeTone) {
                            "good" -> R.drawable.widget_pill_good to R.color.widget_good_text
                            "bad" -> R.drawable.widget_pill_bad to R.color.widget_bad_text
                            else -> R.drawable.widget_pill_today to R.color.widget_usenet_text
                        }
                        setInt(R.id.badge, "setBackgroundResource", bg)
                        setColor(R.id.badge, "setTextColor", fg)
                    } else {
                        setViewVisibility(R.id.badge, View.GONE)
                    }
                    setOnClickFillInIntent(R.id.row, Intent().setData(row.link.toUri()))
                }
                items.addItem(index.toLong(), itemView)
            }
            items.setHasStableIds(true).setViewTypeCount(1)
            setRemoteAdapter(R.id.list, items.build())
            setPendingIntentTemplate(R.id.list, listTemplateIntent(context, 23))
        }

        if (state.footer.isNotEmpty()) {
            setTextViewText(R.id.footer, state.footer)
            setViewVisibility(R.id.footer, View.VISIBLE)
        } else {
            setViewVisibility(R.id.footer, View.GONE)
        }
    }

    return RemoteViews(mapOf(
        SizeF(180f, 56f) to compact,
        SizeF(240f, 110f) to expanded,
    ))
}

private suspend fun lookDownloads(store: Store): DownloadWidgetState = coroutineScope {
    val prefs = store.widgets
    val locked = store.lock
    val nzb = store.load(Kind.NZBduck)?.let { c -> async { widgetCall { Api(c, Kind.NZBduck).queue() } } }
    val tor = store.load(Kind.QBittorrent)?.let { c ->
        async {
            widgetCall {
                val api = Api(c, Kind.QBittorrent)
                (api.torrents("downloading") + api.torrents("errored") + api.torrents("paused")).distinctBy { it.hash }
            }
        }
    }
    if (nzb == null && tor == null) {
        return@coroutineScope downloadWidgetState(null, emptyList(), prefs, locked, connected = false, answered = false)
    }
    val q = nzb?.await()
    val t = tor?.await()
    downloadWidgetState(q, t.orEmpty(), prefs, locked, connected = true, answered = q != null || t != null)
}

private suspend fun lookUpcoming(context: Context, store: Store): Pair<UpcomingWidgetState, Map<String, Bitmap>> = coroutineScope {
    val prefs = store.widgets
    val locked = store.lock
    val today = LocalDate.now()
    val days = prefs.upcomingDays.coerceIn(7, 30)
    val wanted = when (prefs.upcomingKind) {
        "shows" -> listOf(Kind.Sonarr)
        "movies" -> listOf(Kind.Radarr)
        else -> listOf(Kind.Sonarr, Kind.Radarr)
    }
    val apis = wanted.mapNotNull { k -> store.load(k)?.let { c -> widgetCall { k to Api(c, k) } } }
    if (apis.isEmpty()) {
        return@coroutineScope upcomingSummary(emptyList(), today, prefs, locked, connected = false, answered = false) to emptyMap()
    }
    val calls = apis.map { (k, api) ->
        k to async { widgetCall { coming(listOf(api), today, today.plusDays(days - 1L)) } }
    }
    val results = calls.map { (k, job) -> k to job.await() }
    val answered = results.any { it.second != null }
    val missed = results.filter { it.second == null }.map { it.first.label }
    val items = results.mapNotNull { it.second }.flatten().sortedBy { it.day }
    var state = upcomingSummary(items, today, prefs, locked, connected = true, answered = answered)
    if (answered && missed.isNotEmpty()) state = state.copy(footer = "${missed.joinToString(" and ")} did not answer")

    val apiMap = apis.toMap()
    val posters = if (state.showPosters && state.rows.isNotEmpty()) {
        loadWidgetPosters(context, state.rows.filter { it.id > 0 }.distinctBy { it.kind to it.id }.take(MAX_POSTERS), apiMap)
    } else emptyMap()
    state to posters
}

/** The widget's compact two lines (never includes item titles). */
fun summary(q: Queue?, torrents: List<Torrent>): Pair<String, String> {
    val going = q?.items.orEmpty().filter { it.state != "held" }
    val moving = torrents.filter { !it.stopped && !it.broken && !it.done }
    val speed = (q?.speed ?: 0) + moving.sumOf { it.dlspeed }
    val n = going.size + moving.size
    val left = going.sumOf { it.remainingBytes } + moving.sumOf { it.left }
    return (if (q?.paused == true && speed == 0L) "Paused" else if (speed > 0) "${size(speed)}/s" else if (n == 0) "All done" else "Waiting") to
        if (n == 0) "Nothing in the queue" else "${count(n)}, ${size(left)} left"
}

/** Downloads widget state with active queue items and optional privacy redaction when locked. */
fun downloadWidgetState(
    q: Queue?,
    torrents: List<Torrent>,
    prefs: WidgetPrefs = WidgetPrefs(),
    locked: Boolean = false,
    connected: Boolean,
    answered: Boolean,
): DownloadWidgetState {
    if (!connected) {
        return DownloadWidgetState("DUCK", "Connect a downloader", emptyText = "Connect NZBduck or qBittorrent in Settings")
    }
    if (!answered) {
        return DownloadWidgetState("No answer", "Tap to try again", emptyText = "Could not reach your downloader")
    }
    val (big, small) = summary(q, torrents)
    val nzbItems = q?.items.orEmpty()
    val activeTorrents = torrents.filter { !it.done || it.broken }
    val attention = nzbItems.count { it.needsPassword } + activeTorrents.count { it.broken }
    val parts = buildList {
        if (attention > 0) add(if (attention == 1) "1 needs attention" else "$attention need attention")
        if (q != null) {
            val nzbActive = nzbItems.count { it.state != "held" }
            val nzbInfo = when {
                q.paused -> "paused"
                q.speed > 0 -> "${size(q.speed)}/s"
                nzbActive > 0 -> "$nzbActive queued"
                else -> "idle"
            }
            add("Usenet $nzbInfo")
        }
        val movingTorrents = activeTorrents.filter { !it.stopped && !it.broken }
        if (movingTorrents.isNotEmpty()) {
            val torSpeed = movingTorrents.sumOf { it.dlspeed }
            add(if (torSpeed > 0) "Torrents ${size(torSpeed)}/s" else "Torrents ${movingTorrents.size} active")
        } else if (q == null) {
            add("Torrents idle")
        }
    }
    val showTitles = prefs.upcomingTitles && !locked
    val rows = if (!prefs.downloadDetails) emptyList() else buildList {
        nzbItems.take(10).forEachIndexed { idx, i ->
            val title = if (showTitles) i.title else "Usenet download ${idx + 1}"
            val right = if (i.state == "downloading" && i.etaSeconds > 0 && q?.paused != true) "${duration(i.etaSeconds)} left" else size(i.bytes)
            add(DownloadRow(
                id = "nzb:${i.id}",
                kind = Kind.NZBduck,
                title = title,
                status = "Usenet · ${i.says(q ?: Queue())}",
                right = right,
                percent = i.percentage.toInt().coerceIn(0, 100),
                bad = i.needsPassword,
                link = "duck://usenet",
            ))
        }
        activeTorrents.take(10).forEachIndexed { idx, t ->
            val title = if (showTitles) t.title else "Torrent download ${idx + 1}"
            val right = if (t.dlspeed > 0 && t.eta in 1 until 8_640_000) "${duration(t.eta)} left" else size(t.size)
            val status = if (t.dlspeed > 0) "Torrents · ${size(t.dlspeed)}/s · ${(t.progress * 100).toInt()}%" else "Torrents · ${t.says()}"
            add(DownloadRow(
                id = "tor:${t.hash}",
                kind = Kind.QBittorrent,
                title = title,
                status = status,
                right = right,
                percent = (t.progress * 100).toInt().coerceIn(0, 100),
                bad = t.broken,
                link = "duck://torrents",
            ))
        }
    }.take(15)

    val nzbControllable = q != null && (q.paused || nzbItems.isNotEmpty())
    val torControllable = activeTorrents.any { !it.broken }
    val paused = when {
        nzbControllable -> q.paused
        torControllable -> activeTorrents.filter { !it.broken }.all { it.stopped }
        else -> q?.paused == true
    }
    val canTogglePause = !locked && (nzbControllable || torControllable)
    val primaryLink = if (q == null || (nzbItems.isEmpty() && activeTorrents.isNotEmpty())) "duck://torrents" else "duck://usenet"
    val emptyText = if (rows.isEmpty()) "All caught up · queues are idle" else ""

    return DownloadWidgetState(
        big = big,
        small = small,
        extra = parts.joinToString(" · "),
        rows = rows,
        emptyText = emptyText,
        paused = paused,
        canTogglePause = canTogglePause,
        primaryLink = primaryLink,
    )
}

/** Upcoming widget state with posters, titles and air times by default. Redacts when locked or hidden. */
fun upcomingSummary(
    items: List<Dated>,
    today: LocalDate,
    prefs: WidgetPrefs,
    locked: Boolean,
    connected: Boolean,
    answered: Boolean,
): UpcomingWidgetState {
    val days = prefs.upcomingDays.coerceIn(7, 30)
    val scope = when (prefs.upcomingKind) {
        "shows" -> "Shows"
        "movies" -> "Movies"
        else -> "Coming up"
    }
    if (!connected) {
        val who = when (prefs.upcomingKind) {
            "shows" -> "Connect Sonarr"
            "movies" -> "Connect Radarr"
            else -> "Connect Sonarr or Radarr"
        }
        return UpcomingWidgetState(
            headline = scope,
            compactTitle = scope,
            compactDetail = "$who in Settings",
            countLabel = "",
            emptyText = "$who in Settings to see upcoming releases",
            showPosters = false,
        )
    }
    if (!answered) {
        return UpcomingWidgetState(
            headline = scope,
            compactTitle = "No answer",
            compactDetail = "Tap to try again",
            countLabel = "",
            emptyText = "Could not reach your server — tap refresh",
            showPosters = false,
        )
    }
    val end = today.plusDays(days - 1L)
    val filtered = items.filter {
        it.day in today..end && when (prefs.upcomingKind) {
            "shows" -> it.place.kind == Kind.Sonarr
            "movies" -> it.place.kind == Kind.Radarr
            else -> true
        }
    }.sortedBy { it.day }

    if (filtered.isEmpty()) {
        return UpcomingWidgetState(
            headline = scope,
            compactTitle = "Nothing coming up",
            compactDetail = "Next $days days are clear",
            countLabel = "${days}d",
            emptyText = "Nothing coming up in the next $days days",
            showPosters = false,
        )
    }

    val allowTitles = prefs.upcomingTitles && !locked
    val showPosters = allowTitles && prefs.upcomingPosters
    val countLabel = "${filtered.size} · ${days}d"

    if (!allowTitles) {
        val dayRows = filtered.groupBy { it.day }.entries.sortedBy { it.key }.map { (d, list) ->
            val shows = list.count { it.place.kind == Kind.Sonarr }
            val movies = list.count { it.place.kind == Kind.Radarr }
            val counts = buildList {
                if (shows > 0) add(if (shows == 1) "1 show" else "$shows shows")
                if (movies > 0) add(if (movies == 1) "1 movie" else "$movies movies")
            }.joinToString(", ")
            UpcomingRow(
                id = 0,
                kind = if (shows >= movies) Kind.Sonarr else Kind.Radarr,
                title = widgetDayLabel(d, today),
                subtitle = counts,
                whenText = "",
                badge = if (d == today) "Today" else "",
                badgeTone = if (d == today) "today" else "",
                link = "duck://calendar",
            )
        }
        val first = dayRows.first()
        val footer = if (locked) "Titles hidden while locked" else "Titles hidden in Widgets settings"
        return UpcomingWidgetState(
            headline = scope,
            compactTitle = "${filtered.size} coming up",
            compactDetail = "${first.title} · ${first.subtitle}",
            countLabel = countLabel,
            rows = dayRows,
            footer = footer,
            primaryItem = first,
            showPosters = false,
        )
    }

    val rows = filtered.take(MAX_UPCOMING_ROWS).map { d ->
        val subtitle = if (d.place.kind == Kind.Sonarr) {
            d.detail.replace("  ", " · ").trim()
        } else {
            when (d.detail.trim()) {
                "Digital" -> "Digital release"
                "Disc" -> "Disc release"
                "Cinemas" -> "In cinemas"
                else -> d.detail.trim()
            }
        }
        val dayText = widgetDayLabel(d.day, today)
        val whenText = if (d.at.isNotEmpty()) "$dayText · ${d.at}" else dayText
        val (badge, tone) = when {
            d.state == "On disk" -> "On disk" to "good"
            d.bad || d.state == "Missing" -> "Missing" to "bad"
            d.day == today -> "Today" to "today"
            else -> "" to ""
        }
        val host = if (d.place.kind == Kind.Sonarr) "sonarr" else "radarr"
        UpcomingRow(
            id = d.place.id,
            kind = d.place.kind,
            title = d.title,
            subtitle = subtitle,
            whenText = whenText,
            badge = badge,
            badgeTone = tone,
            link = "duck://$host/${d.place.id}",
        )
    }
    val lead = rows.first()
    val extraCount = filtered.size - 1
    val compactDetail = buildString {
        append(lead.whenText)
        if (lead.subtitle.isNotEmpty()) append(" · ${lead.subtitle.substringBefore(" · ")}")
        if (extraCount > 0) append(" (+$extraCount)")
    }
    return UpcomingWidgetState(
        headline = scope,
        compactTitle = lead.title,
        compactDetail = compactDetail,
        countLabel = countLabel,
        rows = rows,
        primaryItem = lead,
        showPosters = showPosters,
    )
}

private val DATE_FMT = DateTimeFormatter.ofPattern("EEE, d MMM", Locale.UK)

private fun widgetDayLabel(d: LocalDate, today: LocalDate): String = when (d) {
    today -> "Today"
    today.plusDays(1) -> "Tomorrow"
    else -> d.format(DATE_FMT)
}

private fun posterKey(kind: Kind, id: Long) = "${kind.name}:$id"

private const val MAX_UPCOMING_ROWS = 20
private const val MAX_POSTERS = MAX_UPCOMING_ROWS
private const val POSTER_W = 164
private const val POSTER_H = 246
private const val POSTER_CACHE_MS = 24L * 60 * 60 * 1000
private const val POSTER_MAX_BYTES = 2L * 1024 * 1024

private val posterHttp = SharedHttp.base.newBuilder()
    .connectTimeout(2, TimeUnit.SECONDS)
    .readTimeout(3, TimeUnit.SECONDS)
    .build()

private suspend fun loadWidgetPosters(
    context: Context,
    rows: List<UpcomingRow>,
    apis: Map<Kind, Api>,
): Map<String, Bitmap> = withTimeoutOrNull(4500) {
    coroutineScope {
        val dir = File(context.cacheDir, "widget_posters").apply { mkdirs() }
        prunePosterCache(dir)
        rows.map { row ->
            async(Dispatchers.IO) {
                val key = posterKey(row.kind, row.id)
                val bmp = fetchPoster(dir, apis[row.kind], row.id)
                if (bmp != null) key to bmp else null
            }
        }.awaitAll().filterNotNull().toMap()
    }
}.orEmpty()

private suspend fun fetchPoster(dir: File, api: Api?, id: Long): Bitmap? {
    if (api == null) return null
    val cacheKey = sha256Hex("${api.kind.name}:${api.hostKey}:$id")
    val file = File(dir, "$cacheKey.img")
    val bytes = if (file.exists() && System.currentTimeMillis() - file.lastModified() < POSTER_CACHE_MS) {
        try { file.readBytes() } catch (_: IOException) { null }
    } else {
        val pic = api.picture("mediacover/$id/poster-250.jpg") ?: return null
        val downloaded = widgetCall {
            val req = Request.Builder().url(pic.first).apply { pic.second.forEach { (k, v) -> header(k, v) } }.build()
            posterHttp.newCall(req).awaitResponse().use { r ->
                if (r.isSuccessful) readBoundedBytes(r.body.byteStream(), POSTER_MAX_BYTES) else null
            }
        }
        if (downloaded != null && downloaded.size in 100..POSTER_MAX_BYTES.toInt()) {
            try {
                val tmp = File(dir, "$cacheKey.tmp")
                tmp.writeBytes(downloaded)
                if (!tmp.renameTo(file)) tmp.delete()
            } catch (_: IOException) {
            }
            downloaded
        } else null
    } ?: return null
    return decodePoster(bytes)
}

private fun decodePoster(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= POSTER_W && bounds.outHeight / (sample * 2) >= POSTER_H) sample *= 2
    val raw = BitmapFactory.decodeByteArray(
        bytes,
        0,
        bytes.size,
        BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        },
    ) ?: return null
    // RGB_565 halves what is sent to the launcher. The layout rounds the corners, so the glass shows around them.
    return raw.scale(POSTER_W, POSTER_H).also { if (it !== raw) raw.recycle() }
}

private fun prunePosterCache(dir: File) {
    val files = dir.listFiles() ?: return
    if (files.size <= 60) return
    files.sortedBy { it.lastModified() }.take(files.size - 40).forEach { it.delete() }
}

private fun sha256Hex(input: String): String =
    MessageDigest.getInstance("SHA-256").digest(input.toByteArray()).joinToString("") { "%02x".format(it) }
