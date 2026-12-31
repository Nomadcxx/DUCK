package io.github.nomadcxx.duck

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Tab(val label: String) { Home("Home"), Now("Now"), Library("Library"), Activity("Activity"), Services("Services") }

/** What is open on top of a screen. */
sealed interface Over {
    data class Controls(val id: Long) : Over
    data class Priority(val item: QueueItem) : Over
    data class Category(val item: QueueItem) : Over
    data class Rename(val item: QueueItem) : Over
    data class Unlock(val item: QueueItem) : Over
    data class RetryLocked(val item: HistoryItem) : Over
    data class Discard(val item: QueueItem) : Over
    data class Remove(val item: HistoryItem) : Over
    data object PauseFor : Over
    data object Downloads : Over
    data class RenameTorrent(val t: Torrent) : Over
    data class TorrentLimit(val t: Torrent) : Over
    data class OfKept(val id: String) : Over
    data object HomeRows : Over
    data class ClearFailed(val list: List<HistoryItem>) : Over
    data class Forget(val kind: Kind) : Over
    data class OfTorrent(val hash: String) : Over
    data class DeleteTorrent(val t: Torrent) : Over
    data class TorrentCategory(val t: Torrent) : Over
    data class TorrentTags(val t: Torrent) : Over
    data class Stuck(val kind: Kind, val item: ArrQueueItem) : Over
    data class DropStuck(val kind: Kind, val item: ArrQueueItem) : Over
}

private fun every(kind: Kind) = when (kind) { Kind.NZBduck -> 2000L; Kind.QBittorrent -> 3000L; Kind.Plex2Jellyfin -> 60_000L; else -> 30_000L }

@Composable
fun DuckApp(m: DuckModel) {
    val p = LocalPalette.current
    var editing by rememberSaveable { mutableStateOf<Kind?>(null) }
    var tab by rememberSaveable { mutableStateOf(if (m.links.isEmpty()) Tab.Services else Tab.entries.find { it.name == m.firstTab } ?: Tab.Home) }
    val network = homeNetwork { m.homeAllowed() }
    // Ask once per start, and only when a home address is saved.
    LaunchedEffect(Unit) { if (m.links.values.any { it.connection.home.isNotBlank() }) network() }
    editing?.let { k ->
        BackHandler { editing = null }
        key(k) { Connect(m, k, network) { editing = null } }
        return
    }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) { Kind.entries.forEach { k -> launch { while (true) { m.poll(k); delay(every(k)) } } } }
    }
    var over by remember { mutableStateOf<Over?>(null) }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(m.notice) {
        val n = m.notice ?: return@LaunchedEffect
        val r = snack.showSnackbar(n.text, if (n.undo != null) "Undo" else null, duration = if (n.undo != null) SnackbarDuration.Long else SnackbarDuration.Short)
        if (r == SnackbarResult.ActionPerformed) n.undo?.invoke()
        if (m.notice === n) m.notice = null
    }
    val place = m.stack.lastOrNull()
    val tabs = rememberSaveableStateHolder()
    BackHandler(place == null && tab != Tab.Home) { tab = Tab.Home }
    BackHandler(place != null) { m.back() }
    // On its side, a phone has no height to spare for a bar.
    val wide = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 480
    Scaffold(
        containerColor = p.bg,
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = { if (place == null && !wide) Tabs(tab, failures = m.live.history.count { it.failed }) { tab = it } },
    ) { inner ->
        Row(Modifier.padding(inner).consumeWindowInsets(inner).imePadding().fillMaxSize()) {
            if (place == null && wide) SideTabs(tab, failures = m.live.history.count { it.failed }) { tab = it }
            Column(Modifier.weight(1f).fillMaxHeight()) {
            SpectrumLine(m.moving)
            when (place) {
                is Place.Job -> m.page?.let { ItemPage(m, it) { o -> over = o } }
                is Place.OfTitle -> key(place) {
                    val at = if (m.links[place.kind]?.route == null) null else m.api(place.kind)?.picture("mediacover/${place.id}/fanart-360.jpg")
                    Behind(at?.first.orEmpty(), at?.second, "back${place.kind}${place.id}") { TitlePage(m, place.kind, place.id) }
                }
                is Place.Releases -> key(place) { ReleasesPage(m, place.hunt) }
                is Place.Find -> key(place) { FindPage(m, place.kind, place.words) }
                is Place.Browse -> key(place) { BrowsePage(m, place) }
                is Place.Person -> key(place) { PersonPage(m, place.id, place.name) }
                is Place.Preview -> key(place) { Behind(place.pick.backdrop, null, place.pick.backdrop) { PreviewPage(m, place.pick) } }
                is Place.OfTorrent -> key(place) { TorrentPage(m, place.hash) }
                is Place.OfCollection -> key(place) { CollectionPage(m, place.id) }
                is Place.Import -> key(place) { ImportPage(m, place.kind, place.item) }
                Place.Order -> OrderPage(m)
                Place.Torrents -> TorrentsPage(m) { over = it }
                Place.Plex -> PlexPage(m)
                null -> {
                    Header(tab.label, m) {
                        listOf(Kind.Sonarr, Kind.Radarr).firstOrNull { m.has(it) }?.let { k -> if (tab == Tab.Home) Square(Icons.search, "Find a show or movie", main = true) { m.open(Place.Find(k)) } }
                        if (tab == Tab.Now && (m.has(Kind.NZBduck) || m.has(Kind.QBittorrent))) Square(Icons.tune, "Speed and limits", plain = true) { over = Over.Downloads }
                        if (tab == Tab.Now && (m.has(Kind.NZBduck) || m.has(Kind.QBittorrent))) Square(Icons.plus, "Add a download", main = true) { m.incoming = Incoming() }
                    }
                    if (tab == Tab.Now) for (k in listOf(Kind.NZBduck, Kind.QBittorrent)) Offline(m, k) { editing = k }
                    if (tab == Tab.Activity) Offline(m, Kind.NZBduck) { editing = Kind.NZBduck }
                    tabs.SaveableStateProvider(tab) {
                        when (tab) {
                            Tab.Home -> Home(m, { tab = Tab.Now }) { tab = Tab.Services }
                            Tab.Now -> Now(m) { over = it }
                            Tab.Library -> Library(m, { editing = it }) { over = it }
                            Tab.Activity -> Activity(m) { over = it }
                            Tab.Services -> Services(m, onEdit = { editing = it }) { over = it }
                        }
                    }
                }
            }
            }
        }
    }
    over?.let { Overlay(m, it, { next -> over = next }) }
    // Keyed, so the next one waiting gets a sheet of its own and not the one just closed.
    m.incoming?.let { key(it) { AddSheet(m, it) } }
}

@Composable
private fun Tabs(on: Tab, failures: Int, pick: (Tab) -> Unit) {
    val p = LocalPalette.current
    val colors = NavigationBarItemDefaults.colors(selectedIconColor = p.onTint, selectedTextColor = p.text, indicatorColor = p.tint, unselectedIconColor = p.text2, unselectedTextColor = p.text2)
    NavigationBar(containerColor = p.surface) { Tab.entries.forEach { t -> NavigationBarItem(t == on, { pick(t) }, { TabIcon(t, failures) }, label = { TabName(t) }, colors = colors) } }
}

@Composable
private fun SideTabs(on: Tab, failures: Int, pick: (Tab) -> Unit) {
    val p = LocalPalette.current
    val colors = NavigationRailItemDefaults.colors(selectedIconColor = p.onTint, selectedTextColor = p.text, indicatorColor = p.tint, unselectedIconColor = p.text2, unselectedTextColor = p.text2)
    // Scrolls, because five items do not fit the shortest screens.
    Box(Modifier.fillMaxHeight().background(p.surface)) { NavigationRail(Modifier.verticalScroll(rememberScrollState()), containerColor = p.surface) { Tab.entries.forEach { t -> NavigationRailItem(t == on, { pick(t) }, { TabIcon(t, failures) }, label = { TabName(t) }, colors = colors) } } }
}

@Composable
private fun TabIcon(t: Tab, failures: Int) = BadgedBox({ if (t == Tab.Activity && failures > 0) Badge(containerColor = LocalPalette.current.bad, contentColor = MaterialTheme.colorScheme.onError) { Text("$failures") } }) {
    Icon(when (t) { Tab.Home -> Icons.home; Tab.Now -> Icons.now; Tab.Library -> Icons.film; Tab.Activity -> Icons.activity; Tab.Services -> Icons.services }, null)
}

/** Five names share the width of the screen, so they stop growing before they would be cut. */
@Composable
private fun TabName(t: Tab) {
    val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
    Text(t.label, style = Type.tab.copy(fontSize = Type.tab.fontSize * minOf(1f, 1.25f / scale)), maxLines = 1)
}

@Composable
private fun Header(title: String, m: DuckModel, action: @Composable () -> Unit) {
    val p = LocalPalette.current
    val route = m.links.toSortedMap().values.firstNotNullOfOrNull { it.route }
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp).heightIn(min = 48.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Image(painterResource(R.drawable.duck), null, Modifier.size(34.dp))
        Text(title, Modifier.weight(1f).semantics { heading() }, p.text, style = Type.heading)
        if (m.links.isNotEmpty()) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (route != null) p.library else p.text2))
            Text(route?.name ?: if (m.links.values.all { it.problem != null }) "Offline" else "Looking", color = p.text2, style = Type.small)
        }
        action()
    }
}

@Composable
fun Offline(m: DuckModel, kind: Kind, onFix: () -> Unit) {
    val p = LocalPalette.current
    val link = m.links[kind] ?: return
    val why = link.problem ?: return
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(p.goldBg).padding(16.dp)) {
        Text(why, color = p.onGold, style = Type.title)
        Text((if (link.readAt > 0) "Showing the list from ${clock(link.readAt)}. " else "") + if (link.badKey) "" else "DUCK keeps trying.", color = p.onGold, style = Type.small)
        if (link.badKey) Pill(if (kind.sessions) "Enter a new password" else "Enter a new key", Modifier.padding(top = 10.dp), main = true, onClick = onFix)
    }
}

@Composable
fun Empty(title: String, text: String) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Image(painterResource(R.drawable.duck), null, Modifier.size(72.dp))
        Text(title, Modifier.padding(top = 16.dp), p.text, style = Type.title)
        Text(text, Modifier.padding(top = 4.dp), p.text2, style = Type.body, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
private fun Now(m: DuckModel, show: (Over) -> Unit) {
    val p = LocalPalette.current
    if (!m.has(Kind.NZBduck) && !m.has(Kind.QBittorrent)) { Empty("No downloader connected", "Open Services and connect NZBduck or qBittorrent."); return }
    // Out of reach, NZBduck must not hide what the other services say.
    val unknown = m.has(Kind.NZBduck) && m.live.queue == null
    val q = m.live.queue ?: Queue()
    val items = q.items.orEmpty()
    val torrents = m.torrents.sortedBy { it.stopped || it.broken }
    val stuck = m.arr.toSortedMap().flatMap { (k, a) -> a.queue.filter { it.stuck }.map { k to it } }
    val locked = items.filter { it.needsPassword }
    val moving = items.filter { it.moving }
    val next = items.filter { !it.moving && !it.needsPassword }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        if (m.live.queue != null) item("speed") {
            val left = items.filter { it.state != "held" }.sumOf { it.remainingBytes }
            Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                Column {
                    val (number, unit) = (if (q.speed == 0L) "0 MiB" else size(q.speed)).split(" ").let { (it[0].toDoubleOrNull()?.let { n -> if (n >= 10) "${n.toInt()}" else it[0] } ?: it[0]) to it[1] }
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(number, color = p.text, style = Type.speed)
                        Text("$unit/s", Modifier.padding(start = 4.dp, bottom = 5.dp), p.text2, style = Type.title)
                    }
                    Text(
                        when {
                            q.paused && q.pauseUntil > 0 -> "Paused until ${clock(q.pauseUntil)}"
                            q.paused -> "Queue is paused"
                            left <= 0 -> "Nothing left to download"
                            q.speed > 0 -> "${size(left)} left, about ${duration(left / q.speed)}"
                            else -> "${size(left)} left"
                        },
                        color = p.text2, style = Type.small,
                    )
                }
                Sparkline(m.live.speeds, Modifier.weight(1f).height(52.dp))
                if (q.paused) Square(Icons.play, "Resume the queue", main = true) { m.resumeAll() }
                else Square(Icons.pause, "Pause the queue", onHold = { show(Over.PauseFor) }) { m.pauseAll() }
            }
        }
        itemsIndexed(m.kept.toList(), { _, k -> "k" + k.id }) { _, k -> Attention(Icons.retry, k.parcel.title, k.why.ifEmpty { "Kept on the phone until ${k.parcel.kind.label} answers." }, "Open", quiet = true) { show(Over.OfKept(k.id)) } }
        itemsIndexed(locked, { _, i -> i.id }) { _, i ->
            Attention(Icons.lock, "${i.title} needs a password", i.passwordUntil?.let { "Held until ${day(it).lowercase().takeIf { d -> d == "today" } ?: day(it)}, ${clock(it)}" } ?: "", "Unlock") { show(Over.Unlock(i)) }
        }
        itemsIndexed(m.live.warnings, { _, w -> "w" + w.key }) { _, w -> Attention(Icons.warn, w.title, w.message, "Dismiss", quiet = true) { m.dismiss(w) } }
        itemsIndexed(torrents.filter { it.broken }, { _, t -> "b" + t.hash }) { _, t -> Attention(Icons.warn, "${t.title} stopped", t.says() + " in qBittorrent.", "Open", quiet = true) { show(Over.OfTorrent(t.hash)) } }
        itemsIndexed(stuck, { _, s -> "${s.first}${s.second.id}" }) { _, (k, s) -> Attention(Icons.warn, "${ReleaseName.parse(s.title).title} is stuck", "${k.label} could not import it.", "See why") { show(Over.Stuck(k, s)) } }
        if (m.tasks.isNotEmpty()) item("plex") { Attention(Icons.warn, "Plex2Jellyfin needs you", count(m.tasks.size) + " to look at", "Open", quiet = true) { m.open(Place.Plex) } }
        if (moving.isNotEmpty()) {
            item("moving") { Section("Moving", count(moving.size)) }
            itemsIndexed(moving, { _, i -> i.id }) { n, i -> GroupedRow(n, moving.size) { QueueRow(i, q, m, show) } }
        }
        if (next.isNotEmpty()) {
            item("next") { Section("Up next", count(next.size)) }
            itemsIndexed(next, { _, i -> i.id }) { n, i -> GroupedRow(n, next.size) { QueueRow(i, q, m, show) } }
        }
        if (torrents.isNotEmpty()) {
            item("torrents") { Section("Torrents", torrents.sumOf { it.dlspeed }.let { if (it > 0) "${size(it)}/s" else count(torrents.size) }) }
            itemsIndexed(torrents, { _, t -> t.hash }) { n, t -> GroupedRow(n, torrents.size) { TorrentRow(m, t) { show(Over.OfTorrent(t.hash)) } } }
        }
        if (!unknown && items.isEmpty() && torrents.isEmpty() && m.kept.isEmpty()) item("empty") { Empty("Nothing is downloading", "Tap + to add an NZB or a torrent, or share one to DUCK from another app.") }
    }
}

fun count(n: Int) = if (n == 1) "1 item" else "$n items"

@Composable
private fun QueueRow(i: QueueItem, q: Queue, m: DuckModel, show: (Over) -> Unit) = ItemRow(
    i.name, i.category, i.track(), i.says(q),
    if (i.state == "downloading" && i.etaSeconds > 0 && !q.paused) "${duration(i.etaSeconds)} left" else size(i.bytes),
    art = { Cover(m, m.ownerOf(nzbDownload(i.id)), i.category) },
    onHold = { show(Over.Controls(i.id)) },
) { m.open(Place.Job(i.id)) }

@Composable
fun Attention(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, text: String, action: String, quiet: Boolean = false, onClick: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 5.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(p.goldBg).padding(horizontal = 16.dp, vertical = 12.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = p.gold)
        Column(Modifier.weight(1f)) {
            Text(title, color = p.onGold, style = Type.title)
            if (text.isNotEmpty()) Text(text, color = p.onGold, style = Type.small)
        }
        Pill(action, main = !quiet, onClick = onClick)
    }
}

@Composable
private fun Activity(m: DuckModel, show: (Over) -> Unit) {
    val p = LocalPalette.current
    if (!m.has(Kind.NZBduck)) { Empty("NZBduck is not connected", "Open Services and connect it to see what finished."); return }
    var filter by rememberSaveable { mutableStateOf("All") }
    val all = m.live.history
    val kinds = all.map { it.category }.distinct().sorted()
    val failures = all.count { it.failed }
    val chosen = if (filter == "All" || filter == "Failed" || filter in kinds) filter else "All"
    var words by rememberSaveable { mutableStateOf("") }
    val shown = all.filter { it.name.replace('.', ' ').contains(words.trim(), true) || it.name.contains(words.trim(), true) }.filter { chosen == "All" || chosen == "Failed" && it.failed || it.category == chosen }
    val failed = shown.filter { it.failed }
    val days = shown.filter { !it.failed }.groupBy { day(it.completedAt) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item("filters") {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp), Arrangement.spacedBy(8.dp)) {
                (listOf("All", "Failed") + kinds).forEach { f -> Chip(if (f == "Failed" && failures > 0) "Failed $failures" else f.replaceFirstChar { it.uppercase() }, f == chosen) { filter = f } }
            }
        }
        if (all.isNotEmpty()) item("find") { OutlinedTextField(words, { words = it }, Modifier.padding(16.dp, 2.dp, 16.dp, 8.dp).fillMaxWidth(), placeholder = { Text("Find in activity") }, singleLine = true) }
        if (failed.size > 1) item("clear") { Row(Modifier.padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) { Text("Failed", Modifier.weight(1f), p.text, style = Type.section); TextButton({ show(Over.ClearFailed(failed)) }) { Text("Clear ${count(failed.size)}", color = p.orangeInk) } } }
        itemsIndexed(failed, { _, i -> i.id }) { _, i ->
            Column(Modifier.padding(horizontal = 16.dp, vertical = 5.dp).clip(RoundedCornerShape(24.dp)).background(p.low)) {
                ItemRow(i.name, i.category, i.track(), i.says(), "${day(i.completedAt)}, ${clock(i.completedAt)}", bad = true, art = { Cover(m, m.ownerOf(nzbDownload(i.id)), i.category) }) { m.open(Place.Job(i.id)) }
                if (i.reason.isNotEmpty()) Text(i.reason.replaceFirstChar { it.uppercase() }, Modifier.padding(horizontal = 16.dp), p.text2, style = Type.body, maxLines = 4)
                Row(Modifier.padding(14.dp), Arrangement.spacedBy(8.dp)) {
                    if (i.canRetry) Pill(if (i.wantsPassword) "Enter password" else "Try again", Modifier.weight(1f), main = true, enabled = !m.busy) { if (i.wantsPassword) show(Over.RetryLocked(i)) else m.retry(i) }
                    Pill("Remove", if (i.canRetry) Modifier else Modifier.weight(1f)) { show(Over.Remove(i)) }
                }
            }
        }
        days.forEach { (d, list) ->
            item("day$d") { Section(d, count(list.size)) }
            itemsIndexed(list, { _, i -> i.id }) { n, i -> GroupedRow(n, list.size) { ItemRow(i.name, i.category, i.track(), i.says(), clock(i.completedAt), art = { Cover(m, m.ownerOf(nzbDownload(i.id)), i.category) }) { m.open(Place.Job(i.id)) } } }
        }
        if (all.size >= m.historySize) item("older") { Pill("Show older", Modifier.padding(16.dp, 12.dp).fillMaxWidth()) { m.moreHistory() } }
        if (shown.isEmpty() && m.live.historyRead) item("empty") { Empty(if (chosen == "Failed") "No failures" else "Nothing finished yet", "Finished downloads show up here.") }
    }
}

@Composable
fun Fact(label: String, value: String) {
    val p = LocalPalette.current
    Column { Text(label, color = p.text2, style = Type.small); Text(value, color = p.text, style = Type.body) }
}

@Composable
private fun ItemPage(m: DuckModel, page: Page, show: (Over) -> Unit) {
    val p = LocalPalette.current
    val q = m.live.queue ?: return
    val item = q.items.orEmpty().find { it.id == page.id }
    val old = m.live.history.find { it.id == page.id }
    val name = item?.name ?: old?.name
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Square(Icons.back, "Back", plain = true) { m.back() }
        Spacer(Modifier.weight(1f))
        if (item != null) Square(Icons.more, "Controls", plain = true) { show(Over.Controls(item.id)) }
        else if (old != null) Square(Icons.bin, "Remove", plain = true) { show(Over.Remove(old)) }
    }
    if (name == null) { Empty("This item is gone", "It is no longer in the queue or in recent activity."); return }
    val r = ReleaseName.parse(name)
    val owner = m.ownerOf(nzbDownload(page.id))
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(m, owner, item?.category ?: old!!.category, 76.dp, 108.dp)
            Column {
                Text(r.title, Modifier.semantics { heading() }, p.text, style = Type.heading)
                Text(listOf(r.detail, r.quality, size(item?.bytes ?: old!!.bytes)).filter { it.isNotEmpty() }.joinToString(", "), Modifier.padding(top = 4.dp), p.text2, style = Type.body)
            }
        }
        TrackBar(item?.track() ?: old!!.track(), Modifier.padding(top = 12.dp))
        Text(item?.says(q) ?: old!!.says(), color = if (old?.failed == true && item == null) p.badText else p.text, style = Type.title)
        val reason = item?.reason ?: old!!.reason
        if (reason.isNotEmpty()) Text(reason.replaceFirstChar { it.uppercase() }, Modifier.padding(top = 4.dp), p.text2, style = Type.body)
        if (item?.needsPassword == true) Pill("Unlock", Modifier.padding(top = 14.dp), main = true) { show(Over.Unlock(item)) }
        if (item == null && old?.canRetry == true) Pill(if (old.wantsPassword) "Enter password" else "Try again", Modifier.padding(top = 14.dp), main = true, enabled = !m.busy) { if (old.wantsPassword) show(Over.RetryLocked(old)) else m.retry(old) }
        if (owner != null) Pill(if (owner.kind == Kind.Sonarr) "Open the show" else "Open the movie", Modifier.padding(top = 14.dp)) { m.open(owner) }
        if (page.stages.isNotEmpty()) {
            Text("What happened", Modifier.padding(top = 26.dp, bottom = 12.dp), p.text, style = Type.section)
            page.stages.forEachIndexed { n, s -> StageRow(s, last = n == page.stages.lastIndex, failed = n == page.stages.lastIndex && item == null && old?.failed == true) }
        }
        if (page.files.isNotEmpty()) {
            Text("Files, ${page.files.count { it.status == "finished" }} of ${page.files.size} finished", Modifier.padding(top = 24.dp, bottom = 8.dp), p.text, style = Type.section)
            page.files.take(60).forEach { f ->
                Row(Modifier.padding(vertical = 5.dp), Arrangement.spacedBy(12.dp)) {
                    Text(f.name, Modifier.weight(1f), p.text2, style = Type.small.copy(fontFamily = Mono), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.MiddleEllipsis)
                    Text(if (f.status == "finished") "Done" else if (f.bytes > 0) "${f.doneBytes * 100 / f.bytes}%" else "", color = p.text2, style = Type.small)
                }
            }
            if (page.files.size > 60) Text("and ${page.files.size - 60} more", color = p.text2, style = Type.small)
        }
        Text("Release name", Modifier.padding(top = 24.dp, bottom = 8.dp), p.text, style = Type.section)
        SelectionContainer { Text(name, Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.low).padding(14.dp), p.text2, style = Type.small.copy(fontFamily = Mono)) }
    }
}

@Composable
private fun StageRow(s: Stage, last: Boolean, failed: Boolean) {
    val p = LocalPalette.current
    val color = when {
        failed -> p.bad
        s.stage.lowercase() in setOf("verify", "repair", "extract", "unpack") -> p.unpack
        s.stage.lowercase() in setOf("publish", "import", "importer") -> p.library
        else -> p.download
    }
    Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(13.dp)) {
        Column(Modifier.width(28.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(28.dp).clip(CircleShape).background(color), Alignment.Center) { Icon(if (failed) Icons.cross else Icons.check, null, Modifier.size(17.dp), if (p.bg == Color(0xFF111318)) p.onOrange else Color.White) }
            if (!last) Box(Modifier.width(4.dp).weight(1f).background(color))
        }
        Column(Modifier.weight(1f).padding(top = 3.dp, bottom = 18.dp)) {
            Row { Text(s.stage, Modifier.weight(1f), p.text, style = Type.title); if (s.time > 0) Text(clock(s.time), color = p.text2, style = Type.small) }
            Text(s.message, color = p.text2, style = Type.small)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(close: () -> Unit, content: @Composable ColumnScope.() -> Unit) = ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 18.dp).padding(bottom = 20.dp), content = content)
}

@Composable
fun SheetTitle(text: String) = Text(text, Modifier.padding(start = 6.dp, bottom = 10.dp), LocalPalette.current.text, style = Type.heading)

@Composable
private fun Overlay(m: DuckModel, over: Over, show: (Over?) -> Unit) {
    val close = { show(null) }
    when (over) {
        is Over.Controls -> {
            val q = m.live.queue
            val i = q?.items.orEmpty().find { it.id == over.id }
            // The item can finish while its controls are open.
            if (q == null || i == null) { LaunchedEffect(Unit) { close() }; return }
            fun run(block: () -> Unit) { close(); block() }
            Sheet(close) {
                SheetTitle(i.title)
                when {
                    i.needsPassword -> SheetRow(Icons.lock, "Unlock") { show(Over.Unlock(i)) }
                    i.state == "held" -> {
                        SheetRow(Icons.play, "Resume") { run { m.resume(i) } }
                        SheetRow(Icons.retry, "Try once now") { run { m.force(i) } }
                    }
                    else -> SheetRow(Icons.pause, "Pause") { run { m.pause(i) } }
                }
                SheetRow(Icons.top, "Move to top") { run { m.toTop(i) } }
                SheetRow(Icons.flag, "Priority", priorityName(i.priority)) { show(Over.Priority(i)) }
                SheetRow(Icons.tag, "Category", i.category) { show(Over.Category(i)) }
                SheetRow(Icons.pen, "Rename") { show(Over.Rename(i)) }
                SheetRow(Icons.bin, "Delete download", danger = true) { show(Over.Discard(i)) }
            }
        }
        is Over.Priority -> Sheet(close) {
            SheetTitle("Priority")
            listOf(1, 0, -1).forEach { v -> SheetRow(Icons.flag, priorityName(v), if (v == over.item.priority) "Now" else "") { close(); m.priority(over.item, v) } }
        }
        is Over.Category -> Sheet(close) {
            SheetTitle("Category")
            m.categories.forEach { c -> SheetRow(Icons.tag, c, if (c == over.item.category) "Now" else "") { close(); m.category(over.item, c) } }
        }
        Over.Downloads -> DownloadsSheet(m, close)
        is Over.TorrentLimit -> TorrentLimits(m, over.t, close)
        is Over.OfKept -> {
            val k = m.kept.find { it.id == over.id }
            // It can be sent while this is open.
            if (k == null) { LaunchedEffect(Unit) { close() }; return }
            Sheet(close) {
                SheetTitle(k.parcel.title)
                Text(k.why.ifEmpty { "DUCK adds it to ${k.parcel.kind.label} as soon as that answers while DUCK is open." }, Modifier.padding(horizontal = 6.dp), LocalPalette.current.text2, style = Type.body)
                SheetRow(Icons.retry, "Send it now") { close(); m.sendKept(k) }
                SheetRow(Icons.bin, "Discard it", danger = true) { close(); m.discardKept(k) }
            }
        }
        Over.HomeRows -> Sheet(close) {
            SheetTitle("Rows on Home")
            (listOf("Status", "Banner", "Coming up", "Just added") + m.home.shelves.map { it.name } + "Space" + m.hidden.sorted()).distinct().forEach { r -> Tick(r, r !in m.hidden) { m.showRow(r, it) } }
        }
        is Over.RenameTorrent -> Ask("Rename", "Name", "Rename", over.t.name, close = close) { n -> m.act(Kind.QBittorrent, "Renamed") { form("torrents/rename", "hash" to over.t.hash, "name" to n.trim()) } }
        is Over.ClearFailed -> Confirm("Clear ${count(over.list.size)}?", "Failed downloads leave Activity and can no longer be tried again from here.", "Clear", close) { m.clearFailed(over.list) }
        Over.PauseFor -> Sheet(close) {
            SheetTitle("Pause the queue for")
            listOf(15, 30, 60, 180, 480).forEach { n -> SheetRow(Icons.pause, duration(n * 60L).removeSuffix(" 0 min")) { close(); m.pauseAll(n) } }
            SheetRow(Icons.pause, "Until I resume it") { close(); m.pauseAll() }
        }
        is Over.Rename -> Ask("Rename", "Name", "Rename", over.item.name, close = close) { m.rename(over.item, it) }
        is Over.Unlock -> Ask("Password for ${over.item.title}", "Archive password", "Unlock", "", secret = true, close = close) { m.unlock(over.item, it) }
        is Over.RetryLocked -> Ask("Password for ${over.item.title}", "Archive password", "Try again", "", secret = true, close = close) { m.retry(over.item, it) }
        is Over.Discard -> Confirm("Delete ${over.item.title}?", "It leaves the queue, and anything already downloaded for it is deleted from the server.", "Delete download", close) { m.discard(over.item) }
        is Over.Remove -> Remove(over.item, close) { m.remove(over.item, it) }
        is Over.Forget -> Confirm("Disconnect from ${over.kind.label}?", "DUCK forgets its addresses and ${if (over.kind.sessions) "login" else "API key"}. ${over.kind.label} itself is not changed.", "Disconnect", close) { m.forget(over.kind) }
        is Over.OfTorrent -> TorrentSheet(m, over.hash, close, show)
        is Over.TorrentCategory -> TorrentCategory(m, over.t, close)
        is Over.TorrentTags -> TorrentTags(m, over.t, close)
        is Over.DeleteTorrent -> DeleteTorrent(over.t, close) { files -> m.act(Kind.QBittorrent, "Deleted ${over.t.title}") { torrent("delete", over.t, "deleteFiles" to "$files") } }
        is Over.Stuck -> Sheet(close) {
            val p = LocalPalette.current
            SheetTitle(ReleaseName.parse(over.item.title).title)
            Text(over.item.why.ifEmpty { "${over.kind.label} gave no reason." }, Modifier.padding(horizontal = 6.dp), p.text2, style = Type.body)
            (over.item.movieId ?: over.item.seriesId)?.let { id -> SheetRow(Icons.film, if (over.kind == Kind.Sonarr) "Open the show" else "Open the movie") { close(); m.open(Place.OfTitle(over.kind, id)) } }
            if (over.item.downloadId.isNotEmpty() && (over.item.stuck || over.item.trackedDownloadState.startsWith("import"))) SheetRow(Icons.check, "Import it by hand") { close(); m.open(Place.Import(over.kind, over.item)) }
            SheetRow(Icons.bin, "Remove it", danger = true) { show(Over.DropStuck(over.kind, over.item)) }
        }
        is Over.DropStuck -> DropStuck(over.kind, over.item, close) { block -> m.act(over.kind, "Removed") { dropFromQueue(over.item.id, block) } }
    }
}

@Composable
fun Confirm(title: String, text: String, action: String, close: () -> Unit, go: () -> Unit) {
    val p = LocalPalette.current
    AlertDialog(close, { TextButton({ close(); go() }) { Text(action, color = p.badInk) } }, dismissButton = { TextButton(close) { Text("Cancel", color = p.text) } }, title = { Text(title) }, text = { Text(text) })
}

@Composable
private fun Remove(i: HistoryItem, close: () -> Unit, go: (Boolean) -> Unit) {
    val p = LocalPalette.current
    var files by remember { mutableStateOf(false) }
    // NZBduck deletes files only while nothing has imported them.
    val canDelete = i.state == "completed"
    AlertDialog(
        close, { TextButton({ close(); go(files) }) { Text(if (files) "Remove and delete files" else "Remove", color = p.badInk) } },
        dismissButton = { TextButton(close) { Text("Cancel", color = p.text) } },
        title = { Text("Remove ${i.title} from Activity?") },
        text = {
            Column {
                Text(if (canDelete) "The downloaded files stay unless you choose to delete them." else if (i.failed) "It can no longer be tried again from here." else "The copy in your library stays.")
                if (canDelete) Row(Modifier.fillMaxWidth().clickable(role = Role.Checkbox) { files = !files }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(files, null); Text("Delete the files too", Modifier.padding(start = 12.dp))
                }
            }
        },
    )
}

@Composable
fun Ask(title: String, label: String, action: String, start: String, secret: Boolean = false, hidden: Boolean = false, close: () -> Unit, go: (String) -> Unit) {
    val p = LocalPalette.current
    var text by remember { mutableStateOf(start) }
    var shown by remember { mutableStateOf(!hidden) }
    AlertDialog(
        close, { TextButton({ close(); go(text) }, enabled = text.isNotBlank()) { Text(action, color = if (text.isBlank()) p.text2 else p.orangeInk) } },
        dismissButton = { TextButton(close) { Text("Cancel", color = p.text) } }, title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, label = { Text(label) }, singleLine = secret,
            visualTransformation = if (shown) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = if (hidden) ({ TextButton({ shown = !shown }) { Text(if (shown) "Hide" else "Show", color = p.text) } }) else null,
            // An archive's password is no login, so password managers should not offer to save it.
            keyboardOptions = if (hidden) KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password) else if (secret) KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii) else KeyboardOptions.Default) },
    )
}

private val exact = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii)
private val web = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri)

@Composable
private fun AddSheet(m: DuckModel, what: Incoming) {
    val p = LocalPalette.current
    var link by remember(what) { mutableStateOf(what.link) }
    val one = what.files.singleOrNull()
    // File names can carry the archive password as "name{{password}}.nzb".
    val (startName, startPassword) = remember(what) { splitPassword(one?.name.orEmpty()) }
    var name by remember(what) { mutableStateOf(startName) }
    var password by remember(what) { mutableStateOf(startPassword) }
    var category by remember(what) { mutableStateOf("") }
    var tags by remember(what) { mutableStateOf(emptySet<String>()) }
    var paused by remember(what) { mutableStateOf(false) }
    var priority by remember(what) { mutableStateOf<Int?>(null) }
    var chosen by remember(what) { mutableStateOf<Boolean?>(null) }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) m.receive(it) }
    val both = m.has(Kind.NZBduck) && m.has(Kind.QBittorrent)
    val torrent = if (what.files.isNotEmpty()) what.torrent else if (link.isNotBlank() && Incoming(link).torrent) true else chosen ?: (what.torrent || !m.has(Kind.NZBduck))
    val kind = if (torrent) Kind.QBittorrent else Kind.NZBduck
    val known by produceState(emptyList<String>() to emptyList<String>(), torrent) { if (torrent) attempt { m.api(Kind.QBittorrent)?.let { value = it.torrentCategories() to it.torrentTags() } } }
    LaunchedEffect(torrent) { category = "" }
    Sheet({ m.nextIncoming() }) {
        Row(Modifier.padding(start = 6.dp, bottom = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Mark(kind, 36.dp); Text("Add to ${kind.label}", Modifier.semantics { heading() }, p.text, style = Type.heading) }
        if (what.files.isNotEmpty()) {
            if (one == null) Text(if (torrent) "${what.files.size} torrents" else "${what.files.size} NZBs", Modifier.padding(horizontal = 6.dp), p.text, style = Type.title)
            what.files.take(5).forEach { Text(it.name.substringBefore("{{"), Modifier.padding(horizontal = 6.dp), p.text2, style = Type.body, maxLines = if (one == null) 1 else 3, overflow = androidx.compose.ui.text.style.TextOverflow.MiddleEllipsis) }
            if (what.files.size > 5) Text("and ${what.files.size - 5} more", Modifier.padding(horizontal = 6.dp), p.text2, style = Type.body)
        } else {
            OutlinedTextField(link, { link = it }, Modifier.fillMaxWidth(), label = { Text(if (both) "Link to an NZB or torrent" else if (torrent) "Magnet or torrent link" else "Link to an NZB") }, singleLine = true, keyboardOptions = web)
            Pill("Choose files instead", Modifier.padding(top = 10.dp)) { picker.launch(arrayOf("*/*")) }
            if (both && !(link.isNotBlank() && Incoming(link).torrent)) Row(Modifier.padding(top = 10.dp), Arrangement.spacedBy(8.dp)) {
                Chip("NZB", !torrent, Modifier.weight(1f)) { chosen = false }
                Chip("Torrent", torrent, Modifier.weight(1f)) { chosen = true }
            }
        }
        if (!m.has(kind)) { Text("${kind.label} is not connected. Connect it in Services first.", Modifier.padding(6.dp, 16.dp), p.badText, style = Type.title); return@Sheet }
        if (what.files.size < 2) OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth().padding(top = 12.dp), label = { Text("Name (optional)") }, singleLine = true, keyboardOptions = exact)
        if (!torrent) {
            OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(if (what.files.size > 1) "Archive password for all (optional)" else "Archive password (optional)") }, singleLine = true, keyboardOptions = exact)
            Text("Priority", Modifier.padding(start = 6.dp, top = 18.dp, bottom = 8.dp), p.text, style = Type.section)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(null, -1, 0, 1).forEach { v -> Chip(if (v == null) "Default" else priorityName(v), v == priority, Modifier.weight(1f), tight = true) { priority = v } } }
        }
        Categories(if (torrent) known.first else m.categories.filter { it != "default" }, category, if (torrent) "None" else "Default", canMake = torrent) { category = it }
        if (torrent) {
            Tags(known.second, tags) { tags = it }
            Column(Modifier.padding(horizontal = 6.dp)) { Tick(if (what.files.size > 1) "Add them paused" else "Add it paused", paused) { paused = it } }
        }
        Pill("Add to ${kind.label}", Modifier.fillMaxWidth().padding(top = 14.dp), main = true, enabled = what.files.isNotEmpty() || link.isNotBlank()) {
            val it = if (what.files.isNotEmpty()) what else Incoming(link)
            if (torrent) m.addTorrent(it, name, category, tags, paused) else m.addNzb(it, name, password, category.ifEmpty { "default" }, priority)
        }
    }
}

/** Asks for the home network when Android has not allowed it yet. Calls [allowed] once it has. */
@Composable
private fun homeNetwork(allowed: () -> Unit): () -> Unit {
    val context = androidx.compose.ui.platform.LocalContext.current
    val ask = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { if (it) allowed() }
    return {
        if (android.os.Build.VERSION.SDK_INT >= 37 && context.checkSelfPermission(LOCAL_NETWORK) != android.content.pm.PackageManager.PERMISSION_GRANTED) ask.launch(LOCAL_NETWORK)
    }
}
private const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

@Composable
private fun Connect(m: DuckModel, kind: Kind, askNetwork: () -> Unit, onDone: () -> Unit) {
    val p = LocalPalette.current
    val old = m.links[kind]?.connection
    var home by rememberSaveable { mutableStateOf(old?.home ?: "") }
    var away by rememberSaveable { mutableStateOf(old?.away ?: "") }
    var user by rememberSaveable { mutableStateOf(old?.user ?: "") }
    // Not saveable: the key must not be written into Android's saved screen state.
    var key by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var trying by remember { mutableStateOf(false) }
    var headers by remember { mutableStateOf("") }
    var more by rememberSaveable { mutableStateOf(!old?.headers.isNullOrEmpty()) }
    var dropHeaders by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { askNetwork() }
    fun go() {
        if (trying) return
        trying = true; problem = null
        scope.launch {
            problem = try {
                val extra = if (headers.isNotBlank()) parseHeaders(headers) else if (dropHeaders) emptyMap() else old?.headers.orEmpty()
                m.connect(kind, Connection(home.trim(), away.trim(), (if (kind.sessions) key else key.trim()).ifEmpty { old?.key ?: "" }, user.trim(), extra))
            } catch (e: AddressProblem) { e.message }
            trying = false
            if (problem == null) onDone()
        }
    }
    Surface(color = p.bg) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), Arrangement.spacedBy(16.dp)) {
            Lockup(kind, height = 52.dp)
            Text("Connect to ${kind.label}", Modifier.semantics { heading() }, p.text, style = Type.heading)
            Text("DUCK uses the home address when it answers, and the away address when it doesn't.", color = p.text2, style = Type.body)
            OutlinedTextField(home, { home = it }, Modifier.fillMaxWidth(), label = { Text("Home address") }, placeholder = { Text("192.168.1.10:${kind.port}") }, singleLine = true, keyboardOptions = web)
            OutlinedTextField(away, { away = it }, Modifier.fillMaxWidth(), label = { Text("Away address (optional)") }, placeholder = { Text("https://…") }, singleLine = true, keyboardOptions = web)
            if (kind == Kind.QBittorrent) OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), label = { Text("User name") }, singleLine = true, keyboardOptions = exact)
            OutlinedTextField(
                key, { key = it }, Modifier.fillMaxWidth(), label = { Text(if (kind.sessions) "Password" else "API key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                supportingText = {
                    Text(when {
                        old != null -> "Leave empty to keep the saved one."
                        kind == Kind.NZBduck -> "In NZBduck, open Settings and copy the API key, not the NZB key."
                        kind == Kind.QBittorrent -> "The one for its web page. Leave empty if it does not ask for a login."
                        kind == Kind.Plex2Jellyfin -> "The one for its web page."
                        else -> "In ${kind.label}, open Settings, General and copy the API key."
                    })
                },
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Go), keyboardActions = KeyboardActions { go() },
            )
            if (!more) SheetRow(Icons.more, "Headers for the away address") { more = true }
            else {
                OutlinedTextField(headers, { headers = it }, Modifier.fillMaxWidth(), label = { Text("Headers for the away address") }, placeholder = { Text("Name: value, one on each line") }, minLines = 2, keyboardOptions = exact,
                    supportingText = { Text(if (!old?.headers.isNullOrEmpty()) "Leave empty to keep the ${old.headers.size} saved." else "Only needed when something such as Cloudflare Access stands in front.") })
                if (!old?.headers.isNullOrEmpty()) Tick("Remove the saved headers", dropHeaders) { dropHeaders = it }
            }
            problem?.let { Text(it, color = p.badText, style = Type.title) }
            Pill(if (trying) "Checking" else "Connect", Modifier.fillMaxWidth(), main = true, enabled = !trying, onClick = ::go)
            Pill("Cancel", Modifier.fillMaxWidth(), onClick = onDone)
        }
    }
}

/** Shown instead of everything else until the person proves who they are. */
@Composable
fun Locked(open: () -> Unit) {
    val p = LocalPalette.current
    val context = LocalContext.current
    // Without a screen lock there is nothing to ask for, and removing one takes the same proof.
    fun ask() = if (context.getSystemService(android.app.KeyguardManager::class.java).isDeviceSecure) unlock(context, "Open DUCK", open) else open()
    LaunchedEffect(Unit) { ask() }
    Column(Modifier.fillMaxSize().background(p.bg).safeDrawingPadding().padding(32.dp), Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Image(painterResource(R.drawable.duck), null, Modifier.size(96.dp))
        Text("DUCK is locked", color = p.text, style = Type.heading)
        Pill("Unlock", main = true) { ask() }
    }
}
