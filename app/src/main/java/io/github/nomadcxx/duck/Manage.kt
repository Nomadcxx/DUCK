package io.github.nomadcxx.duck

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

// ---- Downloads: speed limits and everything that acts on a whole downloader

@Serializable data class NzbStats(val providers: Used = Used())
@Serializable data class Used(val day: Long = 0, val week: Long = 0, val month: Long = 0, val total: Long = 0)
@Serializable data class Transfer(@SerialName("dl_rate_limit") val down: Long = 0, @SerialName("up_rate_limit") val up: Long = 0, @SerialName("dl_info_data") val downloaded: Long = 0, @SerialName("up_info_data") val uploaded: Long = 0, @SerialName("dl_info_speed") val downSpeed: Long = 0, @SerialName("up_info_speed") val upSpeed: Long = 0)

private const val MB = 1L shl 20
/** Reads "12.5" as MiB a second. Null when it is not a number. */
fun speedFrom(text: String): Long? = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in 0.0..100_000.0 }?.let { (it * MB).toLong() }

@Composable
private fun Limit(title: String, now: Long, set: (Long) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    fun name(v: Long) = if (v == 0L) "No limit" else "${size(v)}/s"
    SheetRow(Icons.tune, title, name(now)) { open = !open }
    if (open) FlowRow(Modifier.padding(start = 6.dp, bottom = 8.dp).selectableGroup(), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
        listOf(0L, 1 * MB, 5 * MB, 10 * MB, 25 * MB, 50 * MB).forEach { v -> Chip(if (v == 0L) "No limit" else "${v / MB} MiB/s", v == now) { open = false; set(v) } }
        Chip("Other", false, role = Role.Button) { asking = true }
    }
    if (asking) Ask(title, "MiB a second", "Set", "", keyboard = KeyboardType.Decimal, close = { asking = false }) { speedFrom(it)?.let { v -> open = false; set(v) } }
}

@Composable
fun DownloadsSheet(m: DuckModel, close: () -> Unit) {
    val p = LocalPalette.current
    val q = m.live.queue
    val stats = load(m.has(Kind.NZBduck)) { m.api(Kind.NZBduck)?.get<NzbStats>("stats")?.providers }
    val torrents = load(m.changes) { m.api(Kind.QBittorrent)?.let { it.get<Transfer>("transfer/info") to (it.text("transfer/speedLimitsMode").trim() == "1") } }
    var last by remember { mutableStateOf<Pair<Transfer, Boolean>?>(null) }
    LaunchedEffect(torrents.value) { torrents.value?.let { last = it } }
    Sheet(close) {
        SheetTitle("Speed and limits")
        if (m.has(Kind.NZBduck)) {
            Lockup(Kind.NZBduck, Modifier.padding(start = 6.dp), 32.dp)
            if (q != null) {
                Limit("Download limit", q.limit) { v -> m.act(Kind.NZBduck, if (v == 0L) "NZBduck has no limit" else "NZBduck is limited to ${size(v)}/s") { change("POST", "queue/speedlimit", body("bytes_per_sec" to v)) } }
                SheetRow(if (q.pausedPostProcessing) Icons.play else Icons.pause, if (q.pausedPostProcessing) "Resume unpacking" else "Pause unpacking") {
                    m.act(Kind.NZBduck, if (q.pausedPostProcessing) "Unpacking resumed" else "Unpacking paused") { change("POST", if (q.pausedPostProcessing) "queue/resume-pp" else "queue/pause-pp") }
                }
            }
            if (q != null) Picks("When the queue is empty", listOf("none" to "Do nothing", "pause_queue" to "Pause it", "notify" to "Notify me"), q.endAction) { v -> m.act(Kind.NZBduck, "Changed") { change("PUT", "queue/end-action", body("action" to v)) } }
            if (q != null && q.items.orEmpty().size > 1) SheetRow(Icons.list, "Change the order") { close(); m.open(Place.Order) }
            stats.value?.let { s -> Text("Downloaded ${size(s.day)} today, ${size(s.week)} this week and ${size(s.month)} this month.", Modifier.padding(6.dp, 4.dp), p.text2, style = Type.small) }
        }
        if (m.has(Kind.QBittorrent)) {
            if (m.has(Kind.NZBduck)) Spacer(Modifier.height(22.dp))
            Lockup(Kind.QBittorrent, Modifier.padding(start = 6.dp), 32.dp)
            val now = last
            if (now == null) Waiting(torrents, "Asking qBittorrent")
            else {
                val (t, slow) = now
                Column(Modifier.padding(horizontal = 6.dp)) { Tick("Use the alternative speed limits", slow) { on -> m.act(Kind.QBittorrent, if (on) "Alternative limits on" else "Alternative limits off") { form("transfer/setSpeedLimitsMode", "mode" to if (on) "1" else "0") } } }
                Limit(if (slow) "Alternative download limit" else "Download limit", t.down) { v -> m.act(Kind.QBittorrent, "Download limit changed") { form("transfer/setDownloadLimit", "limit" to "$v") } }
                Limit(if (slow) "Alternative upload limit" else "Upload limit", t.up) { v -> m.act(Kind.QBittorrent, "Upload limit changed") { form("transfer/setUploadLimit", "limit" to "$v") } }
                val running = m.torrents.filter { !it.stopped && !it.done && !it.broken }
                val waiting = m.torrents.filter { it.stopped && !it.done && !it.broken }
                // Only unfinished ones: starting everything would also seed torrents that were stopped on purpose.
                if (running.isNotEmpty()) SheetRow(Icons.pause, "Pause every download", count(running.size)) { m.act(Kind.QBittorrent, "Paused ${count(running.size)}") { torrents("stop", running) } }
                if (waiting.isNotEmpty()) SheetRow(Icons.play, "Resume every download", count(waiting.size)) { m.act(Kind.QBittorrent, "Resumed ${count(waiting.size)}") { torrents("start", waiting) } }
            }
        }
    }
}

/** NZBduck's queue, to drag into another order. */
@Composable
fun OrderPage(m: DuckModel) {
    val p = LocalPalette.current
    val queue = m.live.queue?.items.orEmpty()
    var list by remember { mutableStateOf(queue) }
    var held by remember { mutableStateOf<Long?>(null) }
    var from by remember { mutableIntStateOf(0) }
    var pull by remember { mutableFloatStateOf(0f) }
    // The server's order counts, except while a finger is on it.
    LaunchedEffect(queue, held, m.busy) { if (held == null && !m.busy) list = queue }
    val step = with(androidx.compose.ui.platform.LocalDensity.current) { 64.dp.toPx() }
    fun send(id: Long, to: Int) = m.act(Kind.NZBduck, null) { change("POST", "queue/reorder", body("id" to id, "position" to to)) }
    // NZBduck keeps what it is working on first, whatever the order says.
    fun waits(at: Int) = list.getOrNull(at)?.state in setOf("waiting", "held")
    fun nudge(id: Long, by: Int): Boolean { val at = list.indexOfFirst { it.id == id }; val to = at + by; if (!waits(at) || !waits(to) || m.busy) return false; list = list.toMutableList().apply { add(to, removeAt(at)) }; send(id, to); return true }
    PageTop(m, "Queue order", Kind.NZBduck)
    if (list.isEmpty()) { Empty("The queue is empty", "Downloads show up here while they wait."); return }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { Text("Drag the handle. Something moved past an item with another priority takes that priority.", Modifier.padding(20.dp, 4.dp, 20.dp, 12.dp), p.text2, style = Type.small) }
        itemsIndexed(list, { _, i -> i.id }) { n, i ->
            val mine = held == i.id
            Box(Modifier.zIndex(if (mine) 1f else 0f).graphicsLayer { translationY = if (mine) pull else 0f }) { GroupedRow(if (mine) 0 else n, if (mine) 1 else list.size) {
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).background(if (mine) p.tint else androidx.compose.ui.graphics.Color.Transparent).padding(start = 16.dp, top = 8.dp, bottom = 8.dp).semantics {
                    customActions = listOf(CustomAccessibilityAction("Move up") { nudge(i.id, -1) }, CustomAccessibilityAction("Move down") { nudge(i.id, 1) })
                }, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text(i.title, color = if (mine) p.onTint else p.text, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(if (waits(n)) "${priorityName(i.priority)} priority, ${size(i.bytes)}" else "Being worked on", color = p.text2, style = Type.small) }
                    if (waits(n)) Box(Modifier.sizeIn(minWidth = 56.dp, minHeight = 64.dp).pointerInput(i.id) {
                        fun end() { val at = list.indexOfFirst { it.id == i.id }; held = null; pull = 0f; if (at >= 0 && at != from) send(i.id, at) }
                        detectDragGestures({ held = i.id; pull = 0f; from = list.indexOfFirst { it.id == i.id } }, ::end, ::end) { change, by ->
                            change.consume(); pull += by.y
                            val at = list.indexOfFirst { it.id == i.id }
                            val to = if (pull > step / 2) at + 1 else if (pull < -step / 2) at - 1 else at
                            if (at >= 0 && to != at && waits(to)) { list = list.toMutableList().apply { add(to, removeAt(at)) }; pull -= (to - at) * step }
                        }
                    }, Alignment.Center) { Icon(Icons.grip, "Drag to move", tint = p.text2) }
                }
            } }
        }
    }
}

@Composable
fun TorrentLimits(m: DuckModel, t: Torrent, close: () -> Unit) = Sheet(close) {
    SheetTitle(t.title)
    // It answers -1 where there is none.
    var down by remember { mutableLongStateOf(t.limit.coerceAtLeast(0)) }; var up by remember { mutableLongStateOf(t.upLimit.coerceAtLeast(0)) }
    Limit("Download limit", down) { v -> down = v; m.act(Kind.QBittorrent, "Download limit changed") { torrent("setDownloadLimit", t, "limit" to "$v") } }
    Limit("Upload limit", up) { v -> up = v; m.act(Kind.QBittorrent, "Upload limit changed") { torrent("setUploadLimit", t, "limit" to "$v") } }
    Pill("Done", Modifier.fillMaxWidth().padding(top = 12.dp), onClick = close)
}

// ---- One torrent in detail

@Serializable data class TorrentFile(val index: Int = 0, val name: String = "", val size: Long = 0, val progress: Double = 0.0, val priority: Int = 1)
@Serializable data class Tracker(val url: String = "", val status: Int = 0, val msg: String = "", @SerialName("num_seeds") val seeds: Int = 0, @SerialName("num_leeches") val leeches: Int = 0)
@Serializable data class Peers(val peers: Map<String, Peer> = emptyMap())
@Serializable data class Peer(val client: String = "", val progress: Double = 0.0, @SerialName("dl_speed") val down: Long = 0, @SerialName("up_speed") val up: Long = 0)

suspend fun Api.torrents(action: String, list: List<Torrent>, vararg more: Pair<String, String>) { form("torrents/$action", "hashes" to list.joinToString("|") { it.hash }, *more) }

/** How a tracker is doing. qBittorrent counts -1 for what the tracker never told it, and can send "<none>" as the reason. */
internal fun Tracker.says() = listOfNotNull(
    when (status) { 0 -> "Turned off"; 1 -> "Not contacted yet"; 2 -> "Working"; 3 -> "Contacting it"; else -> msg.takeUnless { it.isBlank() || it == "<none>" } ?: "Not working" },
    "$seeds seeding".takeIf { seeds >= 0 }, "$leeches downloading".takeIf { leeches >= 0 },
).joinToString()

@Composable
fun TorrentPage(m: DuckModel, hash: String, show: (Over) -> Unit) {
    val p = LocalPalette.current
    val api = m.api(Kind.QBittorrent)
    val owner = LocalLifecycleOwner.current
    var tick by remember { mutableIntStateOf(0) }
    var gone by remember { mutableStateOf(false) }
    LaunchedEffect(owner, gone) {
        if (gone) return@LaunchedEffect
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (!gone) {
                delay(5_000)
                tick++
            }
        }
    }
    var part by rememberSaveable { mutableStateOf("Files") }
    val read = load(hash, tick, m.changes) { api?.get<List<Torrent>>("torrents/info?hashes=$hash")?.firstOrNull() ?: throw Unreachable("That torrent is no longer in qBittorrent.") }
    val files = load(hash, tick, m.changes) { api?.get<List<TorrentFile>>("torrents/files?hash=$hash") }
    val trackers = load(hash, tick, m.changes, part) { if (part == "Trackers") api?.get<List<Tracker>>("torrents/trackers?hash=$hash")?.filter { !it.url.startsWith("**") } else null }
    val peers = load(hash, tick, part) { if (part == "Peers") api?.get<Peers>("sync/torrentPeers?hash=$hash")?.peers?.values?.sortedByDescending { it.down + it.up } else null }
    // Stops asking once it is gone, or qBittorrent is out of reach, until told to try again.
    LaunchedEffect(read.problem) { gone = read.problem != null }
    PageTop(m, "Torrent", Kind.QBittorrent) { if (read.value != null && read.problem == null) Square(Icons.more, "Controls", plain = true, size = 40.dp) { show(Over.OfTorrent(hash)) } }
    val t = held(read.value); val f = held(files.value); val tr = held(trackers.value); val pe = held(peers.value)
    if (t == null || read.problem != null) { Waiting(read, "Reading the torrent"); return }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.padding(20.dp, 4.dp)) {
                Text(t.title, color = p.text, style = Type.heading)
                Text(t.name, Modifier.padding(top = 4.dp), p.text2, style = Type.small.copy(fontFamily = Mono))
                TrackBar(t.track())
                Text("${t.says()}. ${size(t.size)}, ${t.seeds} seeding, ratio ${"%.2f".format(t.ratio)}.", color = if (t.broken) p.badText else p.text2, style = Type.body)
                Text("In ${t.folder}", Modifier.padding(top = 4.dp), p.text2, style = Type.small)
                val resume = t.stopped || t.broken
                Pill(if (t.broken) "Try again" else if (resume) "Resume" else "Pause", Modifier.padding(top = 12.dp), main = resume, enabled = !m.busy) {
                    m.act(Kind.QBittorrent, if (t.broken) "Trying ${t.title} again" else if (resume) null else "Paused ${t.title}") { torrent(if (resume) "start" else "stop", t) }
                }
            }
            Row(Modifier.padding(16.dp, 8.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) { listOf("Files", "Trackers", "Peers").forEach { x -> Chip(x, x == part, Modifier.weight(1f)) { part = x } } }
        }
        when (part) {
            "Files" -> if (f == null) item { Waiting(files, "Reading the files") } else itemsIndexed(f, { _, x -> x.index }) { n, x ->
                val on = x.priority > 0
                GroupedRow(n, f.size) {
                    Row(
                        Modifier.fillMaxWidth()
                            .toggleable(value = on, enabled = !m.busy, role = Role.Checkbox) { want ->
                                m.act(Kind.QBittorrent, null) { form("torrents/filePrio", "hash" to hash, "id" to "${x.index}", "priority" to if (want) "1" else "0") }
                            }
                            .heightIn(min = 56.dp).padding(14.dp, 8.dp),
                        Arrangement.spacedBy(12.dp),
                        Alignment.CenterVertically,
                    ) {
                        Checkbox(on, null)
                        Column(Modifier.weight(1f)) {
                            Text(x.name.substringAfterLast('/'), color = if (on) p.text else p.text2, style = Type.body, maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
                            Text(if (on) "${size(x.size)}, ${(x.progress * 100).toInt()}%" else "${size(x.size)}, left out", color = p.text2, style = Type.small)
                        }
                    }
                }
            }
            "Trackers" -> if (tr == null) item { Waiting(trackers, "Reading the trackers") } else {
                itemsIndexed(tr, { idx, x -> "tr:$idx:${x.url}" }) { n, x -> GroupedRow(n, tr.size) { Column(Modifier.padding(16.dp, 12.dp)) {
                    // The rest of the address can hold the owner's private key.
                    Text(x.url.substringAfter("://").substringBefore('/').substringBefore(':'), color = p.text, style = Type.title)
                    Text(x.says(), color = if (x.status == 4) p.badText else p.text2, style = Type.small)
                } } }
                item { Column(Modifier.padding(16.dp, 10.dp)) { if (tr.isEmpty()) Text("This torrent has no trackers. It finds others by itself.", Modifier.padding(6.dp), p.text2, style = Type.body) else Pill("Ask the trackers again", Modifier.fillMaxWidth()) { m.act(Kind.QBittorrent, "Asking the trackers") { torrent("reannounce", t) } } } }
            }
            else -> if (pe == null) item { Waiting(peers, "Reading who is connected") } else {
                itemsIndexed(pe, { idx, x -> "pe:$idx:${x.client}:${x.progress}" }) { n, x -> GroupedRow(n, pe.size) { Row(Modifier.fillMaxWidth().padding(16.dp, 12.dp), Arrangement.spacedBy(8.dp)) {
                    Text(x.client.ifEmpty { "Unknown app" }, Modifier.weight(1f), p.text, style = Type.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("has ${(x.progress * 100).toInt()}%" + (if (x.down > 0) ", gives ${size(x.down)}/s" else "") + if (x.up > 0) ", takes ${size(x.up)}/s" else "", color = p.text2, style = Type.small)
                } } }
                if (pe.isEmpty()) item { Empty("No one is connected", "Peers show up here once the torrent finds them.") }
            }
        }
    }
}

/** Keeps showing the last value while a new one is read. */
@Composable
private fun <T> held(now: T?): T? { var last by remember { mutableStateOf<T?>(null) }; LaunchedEffect(now) { if (now != null) last = now }; return now ?: last }

fun copy(context: Context, label: String, text: String, sensitive: Boolean = false) {
    val clip = ClipData.newPlainText(label, text)
    if (sensitive) {
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

// ---- Shows and movies: editing, deleting, history

/** Changes only what is given, through the bulk editor, so the folder is never touched. */
suspend fun Api.edit(id: Long, profile: Int, extra: Pair<String, String>?, tags: Set<Int>) = change("PUT", "${kind.titles}/editor", buildJsonObject {
    putJsonArray(if (kind == Kind.Sonarr) "seriesIds" else "movieIds") { add(JsonPrimitive(id)) }
    put("qualityProfileId", profile)
    extra?.let { put(it.first, it.second) }
    putJsonArray("tags") { tags.forEach { add(JsonPrimitive(it)) } }
    put("applyTags", "replace")
})
suspend fun Api.deleteTitle(id: Long, files: Boolean, never: Boolean) = change("DELETE", "${kind.titles}/$id?deleteFiles=$files&${if (kind == Kind.Sonarr) "addImportListExclusion" else "addImportExclusion"}=$never")
suspend fun Api.deleteFile(id: Long) = change("DELETE", "${if (kind == Kind.Sonarr) "episodefile" else "moviefile"}/$id")

@Serializable
data class Event(
    val id: Long = 0,
    val seriesId: Long = 0,
    val movieId: Long = 0,
    val sourceTitle: String = "",
    val date: String = "",
    val eventType: String = "",
    val quality: Quality = Quality(),
    val series: Title? = null,
    val movie: Title? = null,
    val episode: Episode? = null,
    val data: Map<String, String?> = emptyMap(),
) {
    val says get() = when (eventType) {
        "grabbed" -> "Sent to the downloader"
        "downloadFolderImported", "seriesFolderImported", "movieFolderImported" -> "Added to the library"
        "downloadFailed" -> "Download failed"
        "downloadIgnored" -> "Ignored"
        "episodeFileDeleted", "movieFileDeleted" -> "File deleted"
        "episodeFileRenamed", "movieFileRenamed" -> "File renamed"
        else -> eventType
    }
    val imported get() = eventType in setOf("downloadFolderImported", "seriesFolderImported", "movieFolderImported")
}
suspend fun Api.events(id: Long): List<Event> = get("history/" + if (kind == Kind.Sonarr) "series?seriesId=$id" else "movie?movieId=$id")
suspend fun Api.recentHistory(size: Int = 60): List<Event> = get<Paged<Event>>("history?pageSize=$size&sortKey=date&sortDirection=descending&includeSeries=true&includeMovie=true").records

@Composable
fun LibraryHistory(m: DuckModel, kinds: List<Kind>) {
    val p = LocalPalette.current
    var kind by rememberSaveable { mutableStateOf(kinds.first()) }
    var filter by rememberSaveable { mutableStateOf("All") }
    val now = kind.takeIf { it in kinds } ?: kinds.first()
    val read = load(now, m.changes) { m.api(now)?.recentHistory(60) }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(16.dp, 0.dp, 16.dp, 6.dp), Arrangement.spacedBy(8.dp)) {
        if (kinds.size > 1) kinds.forEach { k -> Toggle(k.many, k == now) { kind = k } }
        Row(Modifier.selectableGroup(), Arrangement.spacedBy(8.dp)) {
            listOf("All", "Grabbed", "Imported", "Failed").forEach { f -> Chip(f, f == filter) { filter = f } }
        }
    }
    val all = held(read.value.takeIf { read.problem == null }?.let { now to it })?.takeIf { it.first == now }?.second
    if (all == null) { Waiting(read, "Reading ${now.label} history"); return }
    val shown = all.filter {
        when (filter) {
            "Grabbed" -> it.eventType == "grabbed"
            "Imported" -> it.imported
            "Failed" -> it.eventType == "downloadFailed"
            else -> true
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        if (shown.isNotEmpty()) item("sec") { Section("${now.label} history", count(shown.size)) }
        itemsIndexed(shown, { _, x -> x.id }) { n, x ->
            val targetId = if (now == Kind.Sonarr) x.seriesId else x.movieId
            val place = targetId.takeIf { it > 0 }?.let { Place.OfTitle(now, it) }
            val title = x.series?.title ?: x.movie?.title ?: ReleaseName.parse(x.sourceTitle).title
            val sub = listOf(x.episode?.code.orEmpty(), x.says, x.quality.quality.name).filter { it.isNotEmpty() }.joinToString(" · ")
            val whenText = runCatching { Instant.parse(x.date).epochSecond }.getOrNull()?.let { "${day(it)}, ${clock(it)}" }.orEmpty()
            GroupedRow(n, shown.size) {
                Row(
                    Modifier.fillMaxWidth().let { mod -> if (place != null) mod.clickable(role = Role.Button) { m.open(place) } else mod }.padding(14.dp, 10.dp),
                    Arrangement.spacedBy(12.dp),
                    Alignment.CenterVertically,
                ) {
                    Cover(m, place, now.tile)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(title, color = p.text, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(sub, color = if (x.eventType == "downloadFailed") p.badText else p.text2, style = Type.small, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (whenText.isNotEmpty()) Text(whenText, color = p.text2, style = Type.small)
                    }
                }
            }
        }
        if (shown.isEmpty()) item { Empty("Nothing here", "No matching ${now.label} history events yet.") }
    }
}

@Composable
fun EventsSheet(m: DuckModel, kind: Kind, t: Title, close: () -> Unit) {
    val p = LocalPalette.current
    val read = load(kind, t.id) { m.api(kind)?.events(t.id) }
    Sheet(close) {
        SheetTitle("History")
        val all = read.value
        if (all == null) { Waiting(read, "Reading the history"); return@Sheet }
        if (all.isEmpty()) Text("Nothing has happened to it yet.", Modifier.padding(6.dp), p.text2, style = Type.body)
        all.take(60).forEach { x ->
            Column(Modifier.padding(6.dp, 8.dp)) {
                Row { Text(x.says, Modifier.weight(1f), if (x.eventType == "downloadFailed") p.badText else p.text, style = Type.title); Text(runCatching { Instant.parse(x.date).epochSecond }.getOrNull()?.let { "${day(it)}, ${clock(it)}" }.orEmpty(), color = p.text2, style = Type.small) }
                Text(x.sourceTitle, color = p.text2, style = Type.small.copy(fontFamily = Mono), maxLines = 2, overflow = TextOverflow.Ellipsis)
                x.data["message"]?.takeIf { it.isNotBlank() }?.let { Text(it, color = p.text2, style = Type.small) }
            }
        }
        if (all.size > 60) Text("Showing the latest 60 of ${all.size}.", Modifier.padding(6.dp), p.text2, style = Type.small)
    }
}

@Composable
fun EditSheet(m: DuckModel, kind: Kind, t: Title, close: () -> Unit, saved: () -> Unit) {
    val p = LocalPalette.current
    val read = load(kind) { m.api(kind)?.let { it.profiles() to it.labels() } }
    var profile by remember { mutableIntStateOf(t.qualityProfileId) }
    val start = if (kind == Kind.Sonarr) t.seriesType else t.minimumAvailability
    var extra by remember { mutableStateOf(start) }
    var tags by remember { mutableStateOf(t.tags.toSet()) }
    Sheet(close) {
        SheetTitle("Edit ${t.title}")
        val got = read.value
        if (got == null) { Waiting(read, "Reading the choices"); return@Sheet }
        Picks("Quality", got.first.map { "${it.id}" to it.name }, "$profile") { profile = it.toInt() }
        if (kind == Kind.Sonarr) Picks("Numbering", SERIES_TYPES, extra) { extra = it } else Picks("Look for it once it is", AVAILABLE, extra) { extra = it }
        if (got.second.isNotEmpty()) {
            Text("Tags", Modifier.padding(start = 6.dp, top = 14.dp, bottom = 8.dp), p.text, style = Type.section)
            Flow { got.second.forEach { l -> Toggle(l.label, l.id in tags) { tags = if (l.id in tags) tags - l.id else tags + l.id } } }
        }
        if (t.path.isNotEmpty()) Text("Kept in ${t.path}", Modifier.padding(6.dp, 14.dp, 6.dp, 0.dp), p.text2, style = Type.small)
        Pill("Save", Modifier.fillMaxWidth().padding(top = 14.dp), main = true, enabled = !m.busy && (profile != t.qualityProfileId || extra != start || tags != t.tags.toSet())) {
            close(); m.act(kind, "Saved ${t.title}", after = saved) { edit(t.id, profile, if (extra == start) null else (if (kind == Kind.Sonarr) "seriesType" else "minimumAvailability") to extra, tags) }
        }
    }
}

@Composable
fun DeleteTitle(kind: Kind, t: Title, close: () -> Unit, go: (files: Boolean, never: Boolean) -> Unit) {
    val p = LocalPalette.current
    var files by remember { mutableStateOf(false) }
    var never by remember { mutableStateOf(false) }
    AlertDialog(
        close, { TextButton({ close(); go(files, never) }) { Text(if (files) "Delete with files" else "Delete", color = p.badInk) } }, dismissButton = { TextButton(close) { Text("Cancel", color = p.text) } },
        title = { Text("Delete ${t.title}?") },
        text = { Column {
            Text("It leaves ${kind.label}. The files stay unless you choose to delete them.")
            Tick("Delete its files from disk" + t.statistics.sizeOnDisk.let { if (it > 0) ", ${size(it)}" else "" }, files) { files = it }
            Tick("Never add it again from a list", never) { never = it }
        } },
    )
}

// ---- What is wanted, and what is on its way

@Composable
fun Wanted(m: DuckModel, kinds: List<Kind>) {
    val p = LocalPalette.current
    var kind by rememberSaveable { mutableStateOf(kinds.first()) }
    var cutoff by rememberSaveable { mutableStateOf(false) }
    val now = kind.takeIf { it in kinds } ?: kinds.first()
    var shown by remember(now, cutoff) { mutableIntStateOf(50) }
    val path = if (cutoff) "wanted/cutoff" else "wanted/missing"
    // The same call gives episodes from Sonarr and movies from Radarr.
    val read = load(now, cutoff, shown, m.changes) {
        val api = m.api(now) ?: return@load null
        if (now == Kind.Sonarr) api.get<Paged<Episode>>("$path?pageSize=$shown&includeSeries=true&monitored=true&sortKey=episodes.airDateUtc&sortDirection=descending").let { r -> r.totalRecords to r.records.map { e -> Want(e.id, Place.OfTitle(now, e.seriesId), e.series?.title ?: "Unknown show", "${e.code}  ${e.title}") } }
        else api.get<Paged<Title>>("$path?pageSize=$shown&monitored=true&sortKey=movieMetadata.sortTitle&sortDirection=ascending").let { r -> r.totalRecords to r.records.map { t -> Want(t.id, Place.OfTitle(now, t.id), t.title, if (t.year > 0) "${t.year}" else "") } }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(16.dp, 0.dp, 16.dp, 6.dp), Arrangement.spacedBy(8.dp)) {
        if (kinds.size > 1) kinds.forEach { k -> Toggle(k.many, k == now) { kind = k } }
        Toggle("Missing", !cutoff) { cutoff = false }; Toggle("Could be better", cutoff) { cutoff = true }
    }
    val got = held(read.value.takeIf { read.problem == null }?.let { Triple(now, cutoff, it) })?.takeIf { it.first == now && it.second == cutoff }?.third
    if (got == null) { Waiting(read, "Reading what is wanted"); return }
    val (total, list) = got
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { Section(if (cutoff) "Below the quality you want" else "Missing", count(total)) }
        itemsIndexed(list, { _, w -> w.id }) { n, w ->
            GroupedRow(n, list.size) {
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { m.open(w.place) }.padding(14.dp, 8.dp, 8.dp, 8.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
                    Cover(m, w.place, now.tile)
                    Column(Modifier.weight(1f)) { Text(w.title, color = p.text, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(w.detail, color = p.text2, style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    Square(Icons.search, "Search for ${w.title} ${w.detail}", plain = true) { m.act(now, "${now.label} is searching for ${w.title}") { if (now == Kind.Sonarr) searchEpisode(w.id) else searchTitle(w.id) } }
                }
            }
        }
        if (list.isEmpty()) item { Empty("Nothing here", if (cutoff) "Everything you have meets its quality profile." else "Everything monitored that is out is in your library.") }
        else if (list.size < total) item { Pill("Show more", Modifier.padding(16.dp, 12.dp).fillMaxWidth()) { shown += 100 } }
    }
}
private class Want(val id: Long, val place: Place.OfTitle, val title: String, val detail: String)

@Composable
fun Arriving(m: DuckModel, kinds: List<Kind>, show: (Over) -> Unit) {
    val all = kinds.flatMap { k -> m.arr[k]?.queue.orEmpty().map { k to it } }.sortedByDescending { it.second.stuck }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        if (all.isNotEmpty()) item { Section("On the way to your library", count(all.size)) }
        itemsIndexed(all, { _, (k, i) -> "$k${i.id}" }) { n, (k, i) ->
            GroupedRow(n, all.size) {
                val place = (i.movieId ?: i.seriesId)?.let { Place.OfTitle(k, it) }
                ItemRow(i.title, k.tile, Track(if (i.stuck) 2 else 0, i.done, i.stuck), if (i.stuck) i.why.ifEmpty { "Could not be imported" } else i.says(k), if (i.size > 0) size(i.size.toLong()) else "", bad = i.stuck, art = { Cover(m, place, k.tile) }) { show(Over.Stuck(k, i)) }
            }
        }
        if (all.isEmpty()) item { Empty("Nothing on the way", "What Sonarr and Radarr are waiting for shows up here.") }
    }
}

// ---- Collections

@Serializable
data class Collection(val id: Long, val title: String = "", val monitored: Boolean = false, val movies: List<DiscoverMovie> = emptyList(), val missingMovies: Int = 0)
suspend fun Api.collections(): List<Collection> = get<List<Collection>>("collection").sortedBy { it.title }

@Composable
fun Collections(m: DuckModel) {
    val p = LocalPalette.current
    val read = load(m.links[Kind.Radarr]?.connection, m.changes) { m.api(Kind.Radarr)?.collections() }
    val all = held(read.value)
    if (all == null) { Waiting(read, "Reading the collections"); return }
    var words by rememberSaveable { mutableStateOf("") }
    var gaps by rememberSaveable { mutableStateOf(true) }
    val shown = remember(all, words, gaps) { all.filter { it.title.contains(words.trim(), true) && (!gaps || it.missingMovies > 0) } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.padding(16.dp, 0.dp, 16.dp, 10.dp), Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(words, { words = it }, Modifier.fillMaxWidth(), placeholder = { Text(if (all.size == 1) "Filter 1 collection" else "Filter ${all.size} collections") }, singleLine = true)
                Toggle("With movies missing", gaps) { gaps = !gaps }
            }
        }
        itemsIndexed(shown, { _, c -> c.id }) { n, c ->
            GroupedRow(n, shown.size) {
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { m.open(Place.OfCollection(c.id)) }.heightIn(min = 60.dp).padding(16.dp, 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text(c.title, color = p.text, style = Type.title); Text(if (c.monitored) "Monitored" else "Not monitored", color = p.text2, style = Type.small) }
                    Text("${c.movies.size - c.missingMovies} of ${c.movies.size}", color = p.text2, style = Type.small)
                }
            }
        }
        if (shown.isEmpty()) item { Empty("No collections here", if (all.isEmpty()) "Radarr fills these in as you add movies that belong to one." else "Change the filter to see the rest.") }
    }
}

@Composable
fun CollectionPage(m: DuckModel, id: Long) {
    val p = LocalPalette.current
    val read = load(id, m.changes) { m.api(Kind.Radarr)?.get<Collection>("collection/$id") }
    val c = held(read.value)
    PageTop(m, c?.title.orEmpty(), Kind.Radarr)
    if (c == null) { Waiting(read, "Reading the collection"); return }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(14.dp))
            .toggleable(value = c.monitored, enabled = !m.busy, role = Role.Switch) { on ->
                m.act(Kind.Radarr, if (on) "Monitoring ${c.title}" else "No longer monitoring ${c.title}") {
                    change("PUT", "collection", buildJsonObject { putJsonArray("collectionIds") { add(JsonPrimitive(id)) }; put("monitored", on) })
                }
            }
            .heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) { Text("Monitored", color = p.text, style = Type.title); Text("Radarr adds new movies in it by itself", color = p.text2, style = Type.small) }
        Switch(c.monitored, onCheckedChange = null, enabled = !m.busy)
    }
    PickGrid(m, c.movies.sortedBy { it.year }.map { it.pick() })
}

// ---- A month at a glance

@Composable
fun Month(m: DuckModel, kinds: List<Kind>) {
    val p = LocalPalette.current
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val today = LocalDate.now()
    var at by rememberSaveable { mutableStateOf(YearMonth.from(today).toString()) }
    val month = YearMonth.parse(at)
    var picked by rememberSaveable { mutableStateOf(today.toString()) }
    val read = load(kinds, month) {
        val apis = kinds.mapNotNull { m.api(it) }
        val (items, problems) = comingIsolated(apis, month.atDay(1), month.atEndOfMonth())
        if (items.isEmpty() && apis.isNotEmpty() && problems.size == apis.size) throw Unreachable(problems.first())
        items.groupBy { it.day } to problems
    }
    val days = read.value?.first
    val warnings = read.value?.second.orEmpty()
    val first = java.time.temporal.WeekFields.of(locale).firstDayOfWeek
    fun move(n: Long) { val to = month.plusMonths(n); at = to.toString(); picked = (if (to == YearMonth.from(today)) today else to.atDay(1)).toString() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${month.month.getDisplayName(java.time.format.TextStyle.FULL, locale)} ${month.year}", Modifier.weight(1f).padding(start = 4.dp), p.text, style = Type.title)
                    TextButton({ at = YearMonth.from(today).toString(); picked = today.toString() }) { Text("Today") }
                    Square(Icons.back, "Month before", plain = true) { move(-1) }
                    Square(Icons.next, "Month after", plain = true) { move(1) }
                }
                Row { (0L..6L).forEach { Text(first.plus(it).getDisplayName(java.time.format.TextStyle.SHORT, locale), Modifier.weight(1f), p.text2, style = Type.tab, textAlign = TextAlign.Center) } }
                val lead = (month.atDay(1).dayOfWeek.value - first.value + 7) % 7
                (0 until (lead + month.lengthOfMonth() + 6) / 7).forEach { week ->
                    Row { (0..6).forEach { d ->
                        val number = week * 7 + d - lead + 1
                        if (number !in 1..month.lengthOfMonth()) Spacer(Modifier.weight(1f)) else {
                            val date = month.atDay(number); val list = days?.get(date).orEmpty(); val on = "$date" == picked
                            val events = list.groupingBy { it.place.kind }.eachCount()
                            val description = events.entries.joinToString { (k, n) -> "${k.many} $n" }
                            Column(Modifier.weight(1f).heightIn(min = 54.dp).semantics {
                                contentDescription = listOf(date.toString(), description).filter { it.isNotEmpty() }.joinToString(", ")
                                selected = on
                            }.clip(RoundedCornerShape(14.dp)).background(if (on) p.tint else androidx.compose.ui.graphics.Color.Transparent).clickable(onClickLabel = "Show this day", role = Role.Button) { picked = "$date" }, Arrangement.Center, Alignment.CenterHorizontally) {
                                Text("$number", color = if (on) p.onTint else if (date == today) p.orangeInk else p.text, style = Type.title)
                                Row(Modifier.heightIn(min = 16.dp), Arrangement.spacedBy(3.dp), Alignment.CenterVertically) {
                                    kinds.filter { it in events }.forEach { CalendarMark(it) }
                                    if (list.isNotEmpty()) Text("${list.size}", color = if (on) p.onTint else p.text2, style = Type.tab)
                                }
                            }
                        }
                    } }
                }
            }
        }
        warnings.forEachIndexed { idx, w ->
            item("mwarn:$idx") {
                Warn(w)
            }
        }
        if (days == null) item { Waiting(read, "Reading the calendar") }
        else {
            val date = LocalDate.parse(picked); val list = days[date].orEmpty()
            item { Section(day(date.atTime(12, 0).atZone(ZoneId.systemDefault()).toEpochSecond()), if (list.isEmpty()) "" else count(list.size)) }
            itemsIndexed(list, { idx, x -> "${x.place.kind}:${x.place.id}:${x.day}:$idx" }) { n, x -> GroupedRow(n, list.size) { DatedRow(m, x) } }
            if (list.isEmpty()) item { Text("Nothing comes out on this day.", Modifier.padding(20.dp, 6.dp), p.text2, style = Type.body) }
        }
    }
}
