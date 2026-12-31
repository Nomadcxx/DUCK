package io.github.nomadcxx.duck

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import java.io.IOException

const val ALERT_JOB_ID = 4101
const val CHANNEL_DOWNLOADS = "duck_downloads"
const val CHANNEL_ATTENTION = "duck_attention"
private const val NOTIFY_DOWNLOADS_ID = 4201
private const val NOTIFY_ATTENTION_ID = 4202
private const val QBT_ALERT_LIMIT = 100

@Serializable
data class NotifyPrefs(
    val enabled: Boolean = false,
    val minutes: Int = 30,
    val finished: Boolean = true,
    val failed: Boolean = true,
    val attention: Boolean = true,
)

@Serializable
data class AlertMemory(
    val seeded: Boolean = false,
    val seen: List<String> = emptyList(),
)

data class AlertItem(
    val key: String,
    val channel: String,
    val title: String,
    val body: String,
    val publicBody: String,
    val link: String,
)

/** First run records existing markers without alerting; later runs emit only unseen events. */
fun diffAlerts(memory: AlertMemory, current: List<AlertItem>, limit: Int = 200): Pair<AlertMemory, List<AlertItem>> {
    val keys = current.map { it.key }.distinct()
    if (!memory.seeded) return AlertMemory(seeded = true, seen = keys.takeLast(limit)) to emptyList()
    val known = memory.seen.toSet()
    val fresh = current.filter { it.key !in known }.distinctBy { it.key }
    val updated = (memory.seen + keys).distinct().takeLast(limit)
    return AlertMemory(seeded = true, seen = updated) to fresh
}

fun nzbAlerts(queue: Queue?, history: List<HistoryItem>, prefs: NotifyPrefs, locked: Boolean): List<AlertItem> = buildList {
    if (prefs.failed) {
        queue?.items.orEmpty().filter { it.needsPassword }.forEach { i ->
            add(AlertItem(
                key = "nzb:p:${i.id}",
                channel = CHANNEL_ATTENTION,
                title = if (locked) "Download needs a password" else "${i.title} needs a password",
                body = "Open Usenet in DUCK to unlock it.",
                publicBody = "A download needs attention",
                link = "duck://usenet",
            ))
        }
        history.filter { it.failed }.forEach { i ->
            add(AlertItem(
                key = "nzb:h:${i.id}:failed:${i.completedAt}",
                channel = CHANNEL_ATTENTION,
                title = if (locked) "Download failed" else "${i.title} failed",
                body = if (locked) "Open Usenet history in DUCK to see why." else i.reason.ifBlank { i.says() },
                publicBody = "Download failed",
                link = "duck://activity",
            ))
        }
    }
    if (prefs.finished) {
        history.filter { it.state == "completed" || it.state == "claimed" }.forEach { i ->
            add(AlertItem(
                key = "nzb:h:${i.id}:done:${i.completedAt}",
                channel = CHANNEL_DOWNLOADS,
                title = if (locked) "Download finished" else "${i.title} finished",
                body = if (i.state == "claimed") "In your library" else "Ready in NZBduck",
                publicBody = "Download finished",
                link = "duck://activity",
            ))
        }
    }
}

fun arrAlerts(kind: Kind, queue: List<ArrQueueItem>, prefs: NotifyPrefs, locked: Boolean): List<AlertItem> {
    if (!prefs.attention) return emptyList()
    return queue.filter { it.stuck }.map { i ->
        AlertItem(
            key = "arr:${kind.name}:${i.id}:${i.downloadId.ifEmpty { i.trackedDownloadState }}",
            channel = CHANNEL_ATTENTION,
            title = if (locked) "${kind.label} needs attention" else "${ReleaseName.parse(i.title).title} is stuck",
            body = if (locked) "An arrival could not be imported." else i.why.ifBlank { "${kind.label} could not import it." },
            publicBody = "${kind.label} needs attention",
            link = "duck://arriving",
        )
    }
}

fun torrentAlerts(torrents: List<Torrent>, prefs: NotifyPrefs, locked: Boolean): List<AlertItem> = buildList {
    if (prefs.failed) {
        torrents.filter { it.broken }.forEach { t ->
            add(AlertItem(
                key = "qbt:${t.hash}:err",
                channel = CHANNEL_ATTENTION,
                title = if (locked) "Torrent stopped" else "${t.title} stopped",
                body = if (locked) "Open Torrents in DUCK to see why." else "${t.says()} in qBittorrent.",
                publicBody = "Torrent needs attention",
                link = "duck://torrents",
            ))
        }
    }
    if (prefs.finished) {
        torrents.filter { it.done && !it.broken }.forEach { t ->
            add(AlertItem(
                key = "qbt:${t.hash}:done",
                channel = CHANNEL_DOWNLOADS,
                title = if (locked) "Torrent finished" else "${t.title} finished",
                body = "Finished in qBittorrent",
                publicBody = "Download finished",
                link = "duck://torrents",
            ))
        }
    }
}

/** Keeps bursts tidy by collapsing multiple new alerts on the same channel into one summary. */
fun summarizeAlerts(fresh: List<AlertItem>): List<AlertItem> =
    fresh.groupBy { it.channel }.mapNotNull { (channel, items) ->
        when {
            items.isEmpty() -> null
            items.size == 1 -> items.single()
            channel == CHANNEL_DOWNLOADS -> AlertItem(
                key = "sum:$channel",
                channel = channel,
                title = "${items.size} downloads finished",
                body = "Open DUCK to see what finished.",
                publicBody = "${items.size} downloads finished",
                link = items.first().link,
            )
            else -> AlertItem(
                key = "sum:$channel",
                channel = channel,
                title = "${items.size} items need attention",
                body = "Open DUCK to review them.",
                publicBody = "${items.size} items need attention",
                link = items.first().link,
            )
        }
    }

fun notificationsAllowed(context: Context): Boolean {
    val granted = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    val enabled = context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true
    return granted && enabled
}

fun ensureAlertChannels(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    manager.createNotificationChannels(listOf(
        NotificationChannel(CHANNEL_DOWNLOADS, "Downloads", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Finished downloads from NZBduck and qBittorrent"
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        },
        NotificationChannel(CHANNEL_ATTENTION, "Needs attention", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Failed downloads, archive passwords and stuck imports"
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        },
    ))
}

/** Removes any visible DUCK notifications (for example when enabling screen lock). */
fun cancelAllAlerts(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    manager.cancel(NOTIFY_DOWNLOADS_ID)
    manager.cancel(NOTIFY_ATTENTION_ID)
}

/** Schedules or cancels the native JobScheduler check. Android runs periodic jobs inexactly to save battery. */
fun syncAlertSchedule(context: Context, store: Store = Store(context)) {
    val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
    val prefs = store.notify
    val validMinutes = prefs.minutes.coerceIn(15, 60)
    if (!prefs.enabled || !notificationsAllowed(context) || (!prefs.finished && !prefs.failed && !prefs.attention)) {
        scheduler.cancel(ALERT_JOB_ID)
        return
    }
    ensureAlertChannels(context)
    val periodMs = validMinutes * 60_000L
    val existing = scheduler.getPendingJob(ALERT_JOB_ID)
    if (existing != null && existing.intervalMillis == periodMs) return
    val info = JobInfo.Builder(ALERT_JOB_ID, ComponentName(context, AlertJob::class.java))
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        .setPeriodic(periodMs)
        .setPersisted(true)
        .build()
    scheduler.schedule(info)
}

private val alertLock = Mutex()

/** Runs an alert network read while never swallowing coroutine [kotlinx.coroutines.CancellationException]. */
private suspend inline fun <T> alertCall(block: suspend () -> T): T? = try {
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

/** Captures current markers for connected services without alerting, so historic items stay quiet. */
suspend fun seedAlertBaselines(context: Context) {
    pollAlerts(Store(context), post = null)
}

private suspend fun pollAlerts(store: Store, post: ((AlertItem) -> Unit)?) = alertLock.withLock {
    val prefs = store.notify
    val locked = store.lock
    val freshAll = mutableListOf<AlertItem>()

    // NZBduck: read-only history and queue (for password-held items).
    store.load(Kind.NZBduck)?.let { c ->
        val items = withTimeoutOrNull(15_000) {
            alertCall {
                val api = Api(c, Kind.NZBduck)
                val history = api.history(40).items.orEmpty()
                val queue = if (prefs.failed) alertCall { api.queue() } else null
                nzbAlerts(queue, history, prefs, locked)
            }
        }
        if (items != null) {
            val (next, fresh) = diffAlerts(store.alertSeen(Kind.NZBduck), items)
            store.saveAlertSeen(Kind.NZBduck, next)
            freshAll += fresh
        }
    }

    // Sonarr & Radarr: read-only queue for stuck arrivals.
    if (prefs.attention) {
        for (k in listOf(Kind.Sonarr, Kind.Radarr)) {
            store.load(k)?.let { c ->
                val items = withTimeoutOrNull(15_000) {
                    alertCall { arrAlerts(k, Api(c, k).arrQueue(), prefs, locked) }
                }
                if (items != null) {
                    val (next, fresh) = diffAlerts(store.alertSeen(k), items)
                    store.saveAlertSeen(k, next)
                    freshAll += fresh
                }
            }
        }
    }

    // qBittorrent: read-only bounded errored/completed checks so seen history stays within the 200-item window.
    if (prefs.failed || prefs.finished) {
        store.load(Kind.QBittorrent)?.let { c ->
            val items = withTimeoutOrNull(15_000) {
                alertCall {
                    val api = Api(c, Kind.QBittorrent)
                    val list = buildList {
                        if (prefs.failed) addAll(api.torrents("errored", sort = "completion_on", limit = QBT_ALERT_LIMIT))
                        if (prefs.finished) addAll(api.torrents("completed", sort = "completion_on", limit = QBT_ALERT_LIMIT))
                    }.distinctBy { it.hash }
                    torrentAlerts(list, prefs, locked)
                }
            }
            if (items != null) {
                val (next, fresh) = diffAlerts(store.alertSeen(Kind.QBittorrent), items)
                store.saveAlertSeen(Kind.QBittorrent, next)
                freshAll += fresh
            }
        }
    }

    // Plex2Jellyfin is intentionally skipped in background checks to avoid password-lockout retries.
    if (post != null && freshAll.isNotEmpty()) {
        summarizeAlerts(freshAll).forEach(post)
    }
}

class AlertJob : JobService() {
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val store = Store(this)
        if (!store.notify.enabled || !notificationsAllowed(this)) {
            syncAlertSchedule(this, store)
            return false
        }
        ensureAlertChannels(this)
        work?.cancel()
        work = CoroutineScope(Dispatchers.IO).launch {
            try {
                pollAlerts(store) { item ->
                    if (notificationsAllowed(this@AlertJob)) postNotification(item)
                }
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true
    }

    private fun postNotification(item: AlertItem) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val id = if (item.channel == CHANNEL_DOWNLOADS) NOTIFY_DOWNLOADS_ID else NOTIFY_ATTENTION_ID
        val tap = PendingIntent.getActivity(
            this,
            id,
            Intent(this, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(item.link.toUri()),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val publicCopy = Notification.Builder(this, item.channel)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("DUCK")
            .setContentText(item.publicBody)
            .build()
        val notification = Notification.Builder(this, item.channel)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(item.title)
            .setContentText(item.body)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicCopy)
            .setAutoCancel(true)
            .setContentIntent(tap)
            .build()
        manager.notify(id, notification)
    }
}
