package io.github.nomadcxx.duck

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

const val USENET_QUEUE = "Queue"
const val USENET_HISTORY = "History"

enum class Tab(val label: String) { Home("Home"), Usenet("Usenet"), Torrents("Torrents"), Library("Library"), Services("Services") }

/** Migrates saved tab names from older builds/backups cleanly into the 5-tab bar. */
fun normalizeTabName(name: String): String = when (name) {
    "Now", "Activity" -> Tab.Usenet.name
    else -> name
}

/** What is open on top of a screen. */
sealed interface Over {
    data class Controls(val id: Long) : Over
    data class HistoryControls(val item: HistoryItem) : Over
    data class Priority(val item: QueueItem) : Over
    data class Category(val item: QueueItem) : Over
    data class Rename(val item: QueueItem) : Over
    data class Unlock(val item: QueueItem) : Over
    data class RetryLocked(val item: HistoryItem) : Over
    data class Discard(val item: QueueItem) : Over
    data class Remove(val item: HistoryItem) : Over
    data object PauseFor : Over
    data object PauseCustom : Over
    data object Downloads : Over
    data class RenameTorrent(val t: Torrent) : Over
    data class TorrentLimit(val t: Torrent) : Over
    data class OfKept(val id: String) : Over
    data object HomeRows : Over
    data object Navigation : Over
    data object Widgets : Over
    data object Notifications : Over
    data class ClearFailed(val list: List<HistoryItem>) : Over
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
    var over by remember { mutableStateOf<Over?>(null) }
    var homeKind by rememberSaveable { mutableStateOf<Kind?>(null) }
    var homeBooks by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(m.abookReady) { if (!m.abookReady) homeBooks = false }
    var libraryTab by rememberSaveable { mutableStateOf("") }
    var usenetSection by rememberSaveable { mutableStateOf(USENET_QUEUE) }
    val order = remember(m.layout.tabs) {
        Tab.entries.map { it.name }.orderedBy(m.layout.tabs.map(::normalizeTabName)).map(Tab::valueOf)
    }
    var last by rememberSaveable {
        mutableStateOf(if (m.links.isEmpty()) Tab.Services else Tab.entries.find { it.name == normalizeTabName(m.firstTab) } ?: Tab.Home)
    }
    val pager = key(order) { rememberPagerState(initialPage = order.indexOf(last)) { order.size } }
    val tab = order[pager.currentPage]
    SideEffect { last = tab }
    var targetTab by rememberSaveable { mutableStateOf<Tab?>(null) }
    fun go(to: Tab) {
        last = to
        targetTab = to
    }
    val showTabs = editing == null && m.stack.isEmpty()
    LaunchedEffect(targetTab, showTabs, order) {
        val dest = targetTab ?: return@LaunchedEffect
        if (!showTabs) return@LaunchedEffect
        targetTab = null
        val index = order.indexOf(dest)
        if (index >= 0 && pager.currentPage != index) pager.scrollToPage(index)
    }
    val network = homeNetwork { m.homeAllowed() }
    // Ask once per start, and only when a home address is saved.
    LaunchedEffect(Unit) { if (m.links.values.any { it.connection.home.isNotBlank() }) network() }
    // Consume validated duck:// links once unlocked, clearing transient overlays and old pages first.
    LaunchedEffect(m.pendingLink) {
        val pending = m.pendingLink ?: return@LaunchedEffect
        m.pendingLink = null
        editing = null
        over = null
        m.select(null)
        m.clearStack()
        when (val dest = pending.destination) {
            is DeepLink.OpenTab -> {
                if (dest.tab == Tab.Usenet && !m.has(Kind.NZBduck)) {
                    if (dest.usenetSection.isEmpty() && m.has(Kind.QBittorrent)) go(Tab.Torrents)
                    else {
                        go(Tab.Services)
                        m.notice = Notice("Connect NZBduck in Services first.")
                    }
                } else if (dest.tab == Tab.Torrents && !m.has(Kind.QBittorrent)) {
                    go(Tab.Services)
                    m.notice = Notice("Connect qBittorrent in Services first.")
                } else if (dest.libraryTab == Kind.Sonarr.many && !m.has(Kind.Sonarr)) {
                    go(Tab.Services)
                    m.notice = Notice("Connect Sonarr in Services first.")
                } else if (dest.libraryTab == Kind.Radarr.many && !m.has(Kind.Radarr)) {
                    go(Tab.Services)
                    m.notice = Notice("Connect Radarr in Services first.")
                } else if ((dest.libraryTab == COMING || dest.libraryTab == "On the way") && !m.has(Kind.Sonarr) && !m.has(Kind.Radarr)) {
                    go(Tab.Services)
                    m.notice = Notice("Connect Sonarr or Radarr in Services first.")
                } else if (dest.homeAudiobooks && !m.abookReady) {
                    go(Tab.Services)
                    m.notice = Notice("Connect abook.link in Services first.")
                } else {
                    if (dest.usenetSection.isNotEmpty()) usenetSection = dest.usenetSection
                    if (dest.libraryTab.isNotEmpty()) libraryTab = dest.libraryTab
                    if (dest.tab == Tab.Home) homeBooks = dest.homeAudiobooks
                    go(dest.tab)
                }
            }
            is DeepLink.OpenTitle -> {
                if (!m.has(dest.kind)) {
                    go(Tab.Services)
                    m.notice = Notice("Connect ${dest.kind.label} in Services first.")
                } else {
                    go(Tab.Library)
                    m.open(Place.OfTitle(dest.kind, dest.id))
                }
            }
            is DeepLink.OpenAdd -> {
                if (!m.has(dest.kind)) {
                    go(Tab.Services)
                    m.notice = Notice("Connect ${dest.kind.label} in Services first.")
                } else {
                    go(Tab.Library)
                    m.open(Place.Find(dest.kind))
                }
            }
        }
    }
    editing?.let { k ->
        BackHandler { editing = null }
        key(k) { Connect(m, k, network) { editing = null } }
        return
    }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) { Kind.entries.forEach { k -> launch { while (true) { m.poll(k); delay(every(k)) } } } }
    }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(m.notice) {
        val n = m.notice ?: return@LaunchedEffect
        val r = snack.showSnackbar(n.text, if (n.undo != null) "Undo" else null, duration = if (n.undo != null) SnackbarDuration.Long else SnackbarDuration.Short)
        if (r == SnackbarResult.ActionPerformed) n.undo?.invoke()
        if (m.notice === n) m.notice = null
    }
    val place = m.stack.lastOrNull()
    val tabs = rememberSaveableStateHolder()
    val pages = rememberSaveableStateHolder()
    // Forgets where a page was scrolled to once it is closed.
    val seen = remember { mutableSetOf<Long>() }
    LaunchedEffect(place) { val open = m.memoryIds.toSet(); (seen - open).forEach(pages::removeState); seen.clear(); seen += open }
    val managers = listOf(Kind.Sonarr, Kind.Radarr).filter { m.has(it) }
    val activeFailures = m.live.history.count { it.failed && !m.isArchived(it) }
    val brokenTorrents = m.torrents.count { it.broken }
    BackHandler(place == null && tab != Tab.Home) { go(Tab.Home) }
    BackHandler(place != null) { m.back() }
    // On its side, a phone has no height to spare for a bar.
    val wide = LocalWindowInfo.current.containerDpSize.height < 480.dp
    Scaffold(
        containerColor = p.bg,
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = { if (place == null && !wide) Tabs(order, tab, activeFailures, brokenTorrents, ::go) },
    ) { inner ->
        Row(Modifier.padding(inner).consumeWindowInsets(inner).imePadding().fillMaxSize()) {
            if (place == null && wide) SideTabs(order, tab, activeFailures, brokenTorrents, ::go)
            Column(Modifier.weight(1f).fillMaxHeight()) {
                SpectrumLine(m.moving)
                Opened(pages, m.memory) { when (place) {
                    is Place.Job -> m.page?.let { ItemPage(m, it) { o -> over = o } }
                    is Place.OfTitle -> key(place) {
                        val api = m.api(place.kind)
                        val at = if (m.links[place.kind]?.route == null) null else api?.picture("mediacover/${place.id}/fanart-360.jpg")
                        Behind(at?.first.orEmpty(), at?.second, "back${place.kind}${api?.hostKey.orEmpty()}${place.id}") { TitlePage(m, place.kind, place.id) }
                    }
                    is Place.Releases -> key(place) { ReleasesPage(m, place.hunt) }
                    is Place.Find -> key(place) { FindPage(m, place) }
                    is Place.Browse -> key(place) { BrowsePage(m, place) }
                    is Place.Person -> key(place) { PersonPage(m, place.id, place.name) }
                    is Place.Preview -> key(place) { Behind(place.pick.backdrop, null, place.pick.backdrop) { PreviewPage(m, place.pick) } }
                    is Place.OfTorrent -> key(place) { TorrentPage(m, place.hash) { over = it } }
                    is Place.OfCollection -> key(place) { CollectionPage(m, place.id) }
                    is Place.Import -> key(place) { ImportPage(m, place.kind, place.item) }
                    Place.Order -> OrderPage(m)
                    Place.Torrents -> TorrentsPage(m) { over = it }
                    Place.Plex -> PlexPage(m)
                    is Place.Audiobook -> key(place) {
                        AudiobookPage(
                            m,
                            place.entry,
                            toUsenet = { usenetSection = USENET_QUEUE; m.clearStack(); go(Tab.Usenet) },
                            toServices = { m.clearStack(); go(Tab.Services) },
                        )
                    }
                    is Place.AbookBoardBrowse -> key(place) { AbookBoardBrowsePage(m, place.board) }
                    is Place.AbookTrendingBrowse -> key(place) { AbookTrendingBrowsePage(m, place.title, place.topRated) }
                    is Place.AbookPreview -> key(place) { AudiobookPreviewPage(m, place.book) }
                    null -> {
                        HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = m.layout.swipe, key = { order[it] }) { index ->
                            val tab = order[index]
                            val showingBooks = tab == Tab.Home && homeBooks && m.abookReady
                            Column(Modifier.fillMaxSize()) {
                                Header(tab.label, m) {
                                    if (tab == Tab.Home && !showingBooks) Square(Icons.tune, "Customise Home", plain = true, size = 36.dp) { over = Over.HomeRows }
                                    if (managers.isNotEmpty() && ((tab == Tab.Home && !showingBooks) || tab == Tab.Library)) {
                                        val selected = if (tab == Tab.Home) homeKind else managers.find { it.many == libraryTab }
                                        val target = selected?.takeIf { it in managers } ?: managers.first()
                                        Button(
                                            { m.open(Place.Find(target)) },
                                            Modifier.heightIn(min = 36.dp),
                                            shape = RoundedCornerShape(18.dp),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        ) {
                                            Icon(Icons.plus, null, Modifier.size(16.dp))
                                            Text("Add", Modifier.padding(start = 4.dp), style = Type.label.copy(fontSize = 13.sp, lineHeight = 16.sp))
                                        }
                                    }
                                    if (tab == Tab.Usenet && m.has(Kind.NZBduck)) {
                                        Square(Icons.tune, "Speed and limits", plain = true, size = 36.dp) { over = Over.Downloads }
                                        Square(Icons.plus, "Add an NZB", main = true, size = 36.dp) { m.incoming = Incoming(torrent = false) }
                                    }
                                    if (tab == Tab.Torrents && m.has(Kind.QBittorrent)) {
                                        Square(Icons.tune, "Speed and limits", plain = true, size = 36.dp) { over = Over.Downloads }
                                        Square(Icons.plus, "Add a torrent", main = true, size = 36.dp) { m.incoming = Incoming(torrent = true) }
                                    }
                                }
                                if (tab == Tab.Usenet) Offline(m, Kind.NZBduck) { editing = Kind.NZBduck }
                                if (tab == Tab.Torrents) Offline(m, Kind.QBittorrent) { editing = Kind.QBittorrent }
                                tabs.SaveableStateProvider(tab) {
                                    when (tab) {
                                        Tab.Home -> Home(m, homeKind, homeBooks, { homeKind = it; homeBooks = false }, { homeBooks = true }, { over = Over.HomeRows }, ::go)
                                        Tab.Usenet -> UsenetTab(m, usenetSection, { usenetSection = it }, { editing = Kind.NZBduck }) { over = it }
                                        Tab.Torrents -> TorrentsTab(m, active = pager.currentPage == index, connect = { editing = Kind.QBittorrent }) { over = it }
                                        Tab.Library -> Library(m, managers, libraryTab, { libraryTab = it }, { editing = it }) { over = it }
                                        Tab.Services -> Services(m, onEdit = { editing = it }) { over = it }
                                    }
                                }
                            }
                        }
                    }
                } }
            }
        }
    }
    over?.let { Overlay(m, it, { next -> over = next }) }
    m.adding?.let { key(it) { AddTitle(m, it) } }
    // Keyed, so the next one waiting gets a sheet of its own and not the one just closed.
    m.incoming?.let { key(it) { AddSheet(m, it) } }
}

/** Gives each open page its own memory and scroll positions. The tabs, which have no memory, keep their own. */
@Composable
private fun Opened(pages: SaveableStateHolder, memory: PageMemory?, content: @Composable () -> Unit) {
    if (memory == null) content()
    else CompositionLocalProvider(LocalPageMemory provides memory) { pages.SaveableStateProvider(memory.id, content) }
}

@Composable
private fun Tabs(order: List<Tab>, on: Tab, failures: Int, brokenTorrents: Int, pick: (Tab) -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().background(p.surface).navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(p.line))
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).selectableGroup().padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            order.forEach { t ->
                val selected = t == on
                Column(
                    Modifier.weight(1f).heightIn(min = 48.dp).selectable(selected, role = Role.Tab) { pick(t) },
                    Arrangement.Center,
                    Alignment.CenterHorizontally,
                ) {
                    Box(
                        // Not clipped, as the badge grows past it with large text.
                        Modifier.width(48.dp).height(26.dp).background(if (selected) p.tint else Color.Transparent, RoundedCornerShape(13.dp)),
                        Alignment.Center,
                    ) {
                        TabIcon(t, failures, brokenTorrents, tint = if (selected) p.onTint else p.text2)
                    }
                    Spacer(Modifier.height(2.dp))
                    TabName(t, color = if (selected) p.text else p.text2)
                }
            }
        }
    }
}

@Composable
private fun SideTabs(order: List<Tab>, on: Tab, failures: Int, brokenTorrents: Int, pick: (Tab) -> Unit) {
    val p = LocalPalette.current
    val colors = NavigationRailItemDefaults.colors(selectedIconColor = p.onTint, selectedTextColor = p.text, indicatorColor = p.tint, unselectedIconColor = p.text2, unselectedTextColor = p.text2)
    // Scrolls, because five items do not fit the shortest screens.
    Box(Modifier.fillMaxHeight().background(p.surface)) { NavigationRail(Modifier.verticalScroll(rememberScrollState()), containerColor = p.surface) { order.forEach { t -> NavigationRailItem(t == on, { pick(t) }, { TabIcon(t, failures, brokenTorrents) }, label = { TabName(t) }, colors = colors) } } }
}

@Composable
private fun TabIcon(t: Tab, failures: Int, brokenTorrents: Int, tint: Color = LocalContentColor.current) {
    val count = when (t) {
        Tab.Usenet -> failures
        Tab.Torrents -> brokenTorrents
        else -> 0
    }
    // Beside the icon, not over it, and read out as more than a bare number.
    BadgedBox({
        if (count > 0) Badge(
            Modifier.offset(x = 7.dp).semantics { contentDescription = if (t == Tab.Usenet) "$count failed" else "$count stopped by an error" },
            containerColor = LocalPalette.current.bad, contentColor = MaterialTheme.colorScheme.onError,
        ) { Text("$count") }
    }) {
        Icon(when (t) { Tab.Home -> Icons.home; Tab.Usenet -> Icons.usenet; Tab.Torrents -> Icons.torrents; Tab.Library -> Icons.film; Tab.Services -> Icons.services }, null, Modifier.size(20.dp), tint = tint)
    }
}

/** Five names share the width of the screen, allowing readable scaling up to 1.35x before clamping. */
@Composable
private fun TabName(t: Tab, color: Color = Color.Unspecified) {
    val scale = LocalDensity.current.fontScale
    val limit = (LocalWindowInfo.current.containerDpSize.width.value / 320f).coerceIn(1.1f, 1.35f)
    val factor = minOf(1f, limit / scale)
    Text(
        t.label,
        color = color,
        style = Type.tab.copy(fontSize = 11.sp * factor, lineHeight = 14.sp * factor),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun Header(title: String, m: DuckModel, action: @Composable () -> Unit) {
    val p = LocalPalette.current
    val route = m.links.toSortedMap().values.firstNotNullOfOrNull { it.route }
    val compact = LocalWindowInfo.current.containerDpSize.width < 360.dp * LocalDensity.current.fontScale
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 10.dp, top = 2.dp, bottom = 2.dp).heightIn(min = 48.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        Image(painterResource(R.drawable.duck), null, Modifier.size(28.dp))
        Text(title, Modifier.weight(1f).padding(start = 4.dp).semantics { heading() }, p.text, style = Type.heading.copy(fontSize = 20.sp, lineHeight = 25.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (!compact && m.links.isNotEmpty()) {
            Row(Modifier.padding(end = 4.dp), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                val down = m.links.values.count { it.problem != null }
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (down > 0) p.bad else if (route != null) p.library else p.text2))
                Text(if (down == m.links.size) "Offline" else if (down > 0) "$down offline" else when (route) { Route.Home -> "Local"; Route.Away -> "Away"; null -> "Looking" }, color = p.text2, style = Type.small.copy(fontSize = 12.sp))
            }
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
private fun UsenetTab(m: DuckModel, section: String, choose: (String) -> Unit, connect: () -> Unit, show: (Over) -> Unit) {
    if (!m.has(Kind.NZBduck)) {
        Empty("NZBduck is not connected", "Connect NZBduck to watch your Usenet queue and history.")
        Box(Modifier.fillMaxWidth(), Alignment.Center) { Pill("Connect NZBduck", main = true, onClick = connect) }
        return
    }
    val failures = m.live.history.count { it.failed && !m.isArchived(it) }
    val active = if (section == USENET_HISTORY) USENET_HISTORY else USENET_QUEUE
    Row(Modifier.padding(horizontal = 16.dp, vertical = 2.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
        Chip(USENET_QUEUE, active == USENET_QUEUE, Modifier.weight(1f), tight = true, slim = true) { choose(USENET_QUEUE) }
        Chip(if (failures > 0) "$USENET_HISTORY · $failures" else USENET_HISTORY, active == USENET_HISTORY, Modifier.weight(1f), tight = true, slim = true) { choose(USENET_HISTORY) }
    }
    if (active == USENET_HISTORY) UsenetActivity(m, show) else UsenetNow(m, show)
}

@Composable
private fun TorrentsTab(m: DuckModel, active: Boolean, connect: () -> Unit, show: (Over) -> Unit) {
    if (!m.has(Kind.QBittorrent)) {
        Empty("qBittorrent is not connected", "Connect qBittorrent to manage your torrents, categories and speed limits.")
        Box(Modifier.fillMaxWidth(), Alignment.Center) { Pill("Connect qBittorrent", main = true, onClick = connect) }
        return
    }
    TorrentsView(m, show, embedded = true, active = active)
}

@Composable
private fun UsenetNow(m: DuckModel, show: (Over) -> Unit) {
    val p = LocalPalette.current
    val unknown = m.live.queue == null
    val q = m.live.queue ?: Queue()
    val items = q.items.orEmpty()
    val keptNzb = m.kept.filter { it.parcel.kind == Kind.NZBduck }
    val stuck = m.arr.toSortedMap().flatMap { (k, a) ->
        a.queue.filter { it.stuck && (!m.has(Kind.QBittorrent) || it.downloadId.isEmpty() || it.downloadId.startsWith("SABnzbd_nzo_", ignoreCase = true)) }.map { k to it }
    }
    val locked = items.filter { it.needsPassword }
    val moving = items.filter { it.moving }
    val next = items.filter { !it.moving && !it.needsPassword }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        // Out of reach, the banner above says why, and an old speed would look like a current one.
        val offline = m.links[Kind.NZBduck]?.problem != null
        if (unknown && !offline) item("reading") { Waiting(Loaded(null, null) {}, "Reading the queue") }
        // Always there, with a height even when empty: one added later would land out of sight above the list.
        item("speed") {
            if (unknown || offline) { Spacer(Modifier.height(1.dp)); return@item }
            val left = items.filter { it.state != "held" }.sumOf { it.remainingBytes }
            Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                Column {
                    Speed(q.speed)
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
        itemsIndexed(keptNzb, { _, k -> "k" + k.id }) { _, k -> Attention(Icons.retry, k.parcel.title, k.why.ifEmpty { "Kept on the phone until NZBduck answers." }, "Open", quiet = true) { show(Over.OfKept(k.id)) } }
        itemsIndexed(locked, { _, i -> i.id }) { _, i ->
            Attention(Icons.lock, "${i.title} needs a password", i.passwordUntil?.let { "Held until ${day(it).lowercase().takeIf { d -> d == "today" } ?: day(it)}, ${clock(it)}" } ?: "", "Unlock") { show(Over.Unlock(i)) }
        }
        itemsIndexed(m.live.warnings, { idx, w -> "w:$idx:${w.key}" }) { _, w -> Attention(Icons.warn, w.title, w.message, "Dismiss", quiet = true) { m.dismiss(w) } }
        itemsIndexed(stuck, { _, s -> "${s.first}${s.second.id}" }) { _, (k, s) -> Attention(Icons.warn, "${ReleaseName.parse(s.title).title} is stuck", "${k.label} could not import it.", "See why") { show(Over.Stuck(k, s)) } }
        if (m.tasks.isNotEmpty()) item("plex") { Attention(Icons.warn, "Plex2Jellyfin needs you", count(m.tasks.size) + " to look at", "Open", quiet = true) { m.open(Place.Plex) } }
        if (moving.isNotEmpty()) {
            item("moving") { Section("Moving", count(moving.size)) }
            itemsIndexed(moving, { _, i -> i.id }) { n, i -> GroupedRow(n, moving.size, Modifier.animateItem()) { QueueRow(i, q, m, show) } }
        }
        if (next.isNotEmpty()) {
            item("next") { Section("Up next", count(next.size)) }
            itemsIndexed(next, { _, i -> i.id }) { n, i -> GroupedRow(n, next.size, Modifier.animateItem()) { QueueRow(i, q, m, show) } }
        }
        if (!unknown && items.isEmpty() && keptNzb.isEmpty()) item("empty") { Empty("Usenet queue is empty", "Tap + to add an NZB, or share one to DUCK from another app.") }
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
private fun UsenetActivity(m: DuckModel, show: (Over) -> Unit) {
    val p = LocalPalette.current
    var filter by rememberSaveable { mutableStateOf("All") }
    val all = m.live.history
    val active = all.filter { !m.isArchived(it) }
    val archivedCount = all.size - active.size
    val kinds = active.map { it.category }.distinct().sorted()
    val failures = active.count { it.failed }
    val chosen = if (filter in setOf("All", "Failed", "Archived") || filter in kinds) filter else "All"
    var words by rememberSaveable { mutableStateOf("") }
    val shown = filterHistory(all, m.archived, chosen, words)
    val failed = shown.filter { it.failed }
    val days = shown.filter { !it.failed }.groupBy { day(it.completedAt) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item("filters") {
            Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal = 16.dp, vertical = 2.dp), Arrangement.spacedBy(8.dp)) {
                (listOf("All", "Failed", "Archived") + kinds).forEach { f ->
                    val label = when {
                        f == "Failed" && failures > 0 -> "Failed $failures"
                        f == "Archived" && archivedCount > 0 -> "Archived $archivedCount"
                        else -> f.replaceFirstChar { it.uppercase() }
                    }
                    Chip(label, f == chosen, slim = true) { filter = f }
                }
            }
        }
        if (all.isNotEmpty()) item("find") { OutlinedTextField(words, { words = it }, Modifier.padding(16.dp, 2.dp, 16.dp, 8.dp).fillMaxWidth(), placeholder = { Text("Find in Usenet history") }, singleLine = true) }
        if (chosen != "Archived" && failed.size > 1) item("clear") { Row(Modifier.padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) { Text("Failed", Modifier.weight(1f), p.text, style = Type.section); TextButton({ show(Over.ClearFailed(failed)) }) { Text("Clear ${count(failed.size)}", color = p.orangeInk) } } }
        itemsIndexed(failed, { _, i -> i.id }) { _, i ->
            Column(Modifier.animateItem().padding(horizontal = 16.dp, vertical = 5.dp).clip(RoundedCornerShape(24.dp)).background(p.low)) {
                ItemRow(i.name, i.category, i.track(), i.says(), "${day(i.completedAt)}, ${clock(i.completedAt)}", bad = true, art = { Cover(m, m.ownerOf(nzbDownload(i.id)), i.category) }, onHold = { show(Over.HistoryControls(i)) }) { m.open(Place.Job(i.id)) }
                if (i.reason.isNotEmpty()) Text(i.reason.replaceFirstChar { it.uppercase() }, Modifier.padding(horizontal = 16.dp), p.text2, style = Type.body, maxLines = 4)
                Row(Modifier.padding(14.dp), Arrangement.spacedBy(8.dp)) {
                    if (chosen == "Archived") {
                        Pill("Unarchive", Modifier.weight(1f), main = true) { m.archive(i, false) }
                        Pill("Remove") { show(Over.Remove(i)) }
                    } else {
                        if (i.canRetry) Pill(if (i.wantsPassword) "Enter password" else "Try again", Modifier.weight(1f), main = true, enabled = !m.busy) { if (i.wantsPassword) show(Over.RetryLocked(i)) else m.retry(i) }
                        Pill("Remove", if (i.canRetry) Modifier else Modifier.weight(1f)) { show(Over.Remove(i)) }
                    }
                }
            }
        }
        days.forEach { (d, list) ->
            item("day$d") { Section(d, count(list.size)) }
            itemsIndexed(list, { _, i -> i.id }) { n, i ->
                GroupedRow(n, list.size, Modifier.animateItem()) {
                    ItemRow(i.name, i.category, i.track(), i.says(), clock(i.completedAt), art = { Cover(m, m.ownerOf(nzbDownload(i.id)), i.category) }, onHold = { show(Over.HistoryControls(i)) }) { m.open(Place.Job(i.id)) }
                }
            }
        }
        if (all.size >= m.historySize) item("older") { Pill("Show older", Modifier.padding(16.dp, 12.dp).fillMaxWidth()) { m.moreHistory() } }
        if (!m.live.historyRead && m.links[Kind.NZBduck]?.problem == null) item("reading") { Waiting(Loaded(null, null) {}, "Reading the history") }
        if (shown.isEmpty() && m.live.historyRead) item("empty") {
            if (words.isNotBlank()) Empty("Nothing matches", if (all.size >= m.historySize) "Try fewer words, or choose Show older to look further back." else "Try fewer words or another filter.")
            else when (chosen) {
                "Failed" -> Empty("No failures", "Failed downloads show up here.")
                "Archived" -> Empty("No archived items", "Archive finished or failed items to keep History tidy without deleting them from NZBduck.")
                else -> Empty("Nothing finished yet", "Finished downloads show up here.")
            }
        }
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
    val q = m.live.queue ?: Queue()
    val item = q.items.orEmpty().find { it.id == page.id }
    val old = m.live.history.find { it.id == page.id }
    val name = item?.name ?: old?.name
    PageTop(m, "Download", Kind.NZBduck) {
        if (item != null) Square(Icons.more, "Controls", plain = true, size = 40.dp) { show(Over.Controls(item.id)) }
        else if (old != null) Square(Icons.more, "Controls", plain = true, size = 40.dp) { show(Over.HistoryControls(old)) }
    }
    if (name == null) { Empty("This item is gone", "It is no longer in the queue or in recent history."); return }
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
        if (item == null && old != null) {
            val isArchived = m.isArchived(old)
            Pill(if (isArchived) "Unarchive" else "Archive", Modifier.padding(top = 10.dp)) { m.archive(old, !isArchived) }
        }
        if (owner != null) Pill(if (owner.kind == Kind.Sonarr) "Open the show" else "Open the movie", Modifier.padding(top = 14.dp)) { m.open(owner) }
        if (page.stages.isNotEmpty()) {
            Text("What happened", Modifier.padding(top = 26.dp, bottom = 12.dp), p.text, style = Type.section)
            page.stages.forEachIndexed { n, s -> StageRow(s, last = n == page.stages.lastIndex, failed = n == page.stages.lastIndex && item == null && old?.failed == true) }
        }
        if (page.files.isNotEmpty()) {
            Text("Files, ${page.files.count { it.status == "finished" }} of ${page.files.size} finished", Modifier.padding(top = 24.dp, bottom = 8.dp), p.text, style = Type.section)
            page.files.take(60).forEach { f ->
                Row(Modifier.padding(vertical = 5.dp), Arrangement.spacedBy(12.dp)) {
                    Text(f.name, Modifier.weight(1f), p.text2, style = Type.small.copy(fontFamily = Mono), maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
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
fun Sheet(close: () -> Unit, canDismiss: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val state = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { canDismiss || it != SheetValue.Hidden },
    )
    ModalBottomSheet(onDismissRequest = { if (canDismiss) close() }, sheetState = state) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 18.dp).padding(bottom = 20.dp), content = content)
    }
}

@Composable
fun SheetTitle(text: String) = Text(text, Modifier.padding(start = 6.dp, bottom = 10.dp).semantics { heading() }, LocalPalette.current.text, style = Type.heading)

@Composable
private fun Arrange(names: List<String>, save: (List<String>) -> Unit, content: @Composable (String) -> Unit) {
    names.forEachIndexed { index, name -> key(name) {
        fun move(to: Int) = save(names.toMutableList().apply { add(to, removeAt(index)) })
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { content(name) }
            IconButton({ move(index - 1) }, enabled = index > 0) { Icon(Icons.up, "Move $name up") }
            IconButton({ move(index + 1) }, enabled = index < names.lastIndex) { Icon(Icons.down, "Move $name down") }
        }
    } }
}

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
        is Over.HistoryControls -> {
            val i = over.item
            val isArchived = m.isArchived(i)
            Sheet(close) {
                SheetTitle(i.title)
                SheetRow(Icons.archive, if (isArchived) "Unarchive" else "Archive", if (isArchived) "Move back to History" else "Hide locally only") {
                    close()
                    m.archive(i, !isArchived)
                }
                if (i.failed && i.canRetry) {
                    SheetRow(Icons.retry, if (i.wantsPassword) "Enter password" else "Try again") {
                        if (i.wantsPassword) show(Over.RetryLocked(i)) else { close(); m.retry(i) }
                    }
                }
                SheetRow(Icons.bin, "Remove from NZBduck", danger = true) { show(Over.Remove(i)) }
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
            SheetTitle("Customise Home")
            Tick("Smaller posters", m.layout.compact) { m.arrange(m.layout.copy(compact = it)) }
            Text("Choose and reorder rows. Empty rows stay hidden.", Modifier.padding(vertical = 10.dp), style = Type.small)
            Arrange(m.homeRows(), { m.arrange(m.layout.copy(rows = it)) }) { name ->
                Tick(name, name !in m.hidden) { m.showRow(name, it) }
            }
            SheetRow(Icons.retry, "Restore Home defaults") { m.resetHome() }
        }
        Over.Navigation -> Sheet(close) {
            SheetTitle("Navigation")
            Tick("Swipe between tabs", m.layout.swipe) { m.arrange(m.layout.copy(swipe = it)) }
            Text("Choose a starting tab and arrange the tab bar.", Modifier.padding(vertical = 10.dp), style = Type.small)
            val currentStart = normalizeTabName(m.firstTab)
            Arrange(Tab.entries.map { it.name }.orderedBy(m.layout.tabs.map(::normalizeTabName)), { m.arrange(m.layout.copy(tabs = it)) }) { name ->
                Choice(name, currentStart == name) { m.startOn(name) }
            }
            SheetRow(Icons.retry, "Restore navigation defaults") {
                m.startOn("Home")
                m.arrange(m.layout.copy(tabs = emptyList(), swipe = true))
            }
        }
        Over.Widgets -> WidgetsSheet(m, close)
        Over.Notifications -> NotificationsSheet(m, close)
        is Over.RenameTorrent -> Ask("Rename", "Name", "Rename", over.t.name, close = close) { n -> m.act(Kind.QBittorrent, "Renamed") { form("torrents/rename", "hash" to over.t.hash, "name" to n.trim()) } }
        is Over.ClearFailed -> Confirm("Clear ${count(over.list.size)}?", "Failed downloads leave History and can no longer be tried again from here.", "Clear", close) { m.clearFailed(over.list) }
        Over.PauseFor -> Sheet(close) {
            SheetTitle("Pause the queue for")
            listOf(15, 30, 60, 180, 480).forEach { n -> SheetRow(Icons.pause, duration(n * 60L).removeSuffix(" 0 min")) { close(); m.pauseAll(n) } }
            SheetRow(Icons.pen, "Custom time…") { show(Over.PauseCustom) }
            SheetRow(Icons.pause, "Until I resume it") { close(); m.pauseAll() }
        }
        Over.PauseCustom -> Ask("Pause the queue", "Minutes (1 to 1440)", "Pause", "45", keyboard = KeyboardType.Number, close = close) { raw ->
            val mins = raw.trim().toIntOrNull()?.takeIf { it in 1..1440 }
            if (mins != null) m.pauseAll(mins) else m.notice = Notice("Enter between 1 and 1440 minutes.")
        }
        is Over.Rename -> Ask("Rename", "Name", "Rename", over.item.name, close = close) { m.rename(over.item, it) }
        is Over.Unlock -> Ask("Password for ${over.item.title}", "Archive password", "Unlock", "", secret = true, hidden = true, close = close) { m.unlock(over.item, it) }
        is Over.RetryLocked -> Ask("Password for ${over.item.title}", "Archive password", "Try again", "", secret = true, hidden = true, close = close) { m.retry(over.item, it) }
        is Over.Discard -> Confirm("Delete ${over.item.title}?", "It leaves the queue, and anything already downloaded for it is deleted from the server.", "Delete download", close) { m.discard(over.item) }
        is Over.Remove -> Remove(over.item, close) { m.remove(over.item, it) }
        is Over.OfTorrent -> TorrentSheet(m, over.hash, close, show)
        is Over.TorrentCategory -> TorrentCategory(m, over.t, close)
        is Over.TorrentTags -> TorrentTags(m, over.t, close)
        is Over.DeleteTorrent -> DeleteTorrent(over.t, close) { files -> if (m.stack.lastOrNull() == Place.OfTorrent(over.t.hash)) m.back(); m.act(Kind.QBittorrent, "Deleted ${over.t.title}") { torrent("delete", over.t, "deleteFiles" to "$files") } }
        is Over.Stuck -> Sheet(close) {
            val p = LocalPalette.current
            SheetTitle(ReleaseName.parse(over.item.title).title)
            Text(over.item.why.ifEmpty { "${over.kind.label} gave no reason." }, Modifier.padding(horizontal = 6.dp), p.text2, style = Type.body)
            (over.item.movieId ?: over.item.seriesId)?.let { id -> SheetRow(Icons.film, if (over.kind == Kind.Sonarr) "Open the show" else "Open the movie") { close(); m.open(Place.OfTitle(over.kind, id)) } }
            if (over.item.downloadId.isNotEmpty() && (over.item.stuck || over.item.trackedDownloadState.startsWith("import"))) SheetRow(Icons.check, "Import it by hand") { close(); m.open(Place.Import(over.kind, over.item)) }
            SheetRow(Icons.bin, "Remove it", danger = true) { show(Over.DropStuck(over.kind, over.item)) }
        }
        is Over.DropStuck -> DropStuck(over.kind, over.item, close) { files, block -> m.act(over.kind, "Removed") { dropFromQueue(over.item.id, files, block) } }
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
        title = { Text("Remove ${i.title} from History?") },
        text = {
            Column {
                Text(if (canDelete) "The downloaded files stay unless you choose to delete them." else if (i.failed) "It can no longer be tried again from here." else "The copy in your library stays.")
                if (canDelete) Row(Modifier.fillMaxWidth().toggleable(files, role = Role.Checkbox) { files = it }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(files, null); Text("Delete the files too", Modifier.padding(start = 12.dp))
                }
            }
        },
    )
}

@Composable
fun Ask(title: String, label: String, action: String, start: String, secret: Boolean = false, hidden: Boolean = false, keyboard: KeyboardType? = null, close: () -> Unit, go: (String) -> Unit) {
    val p = LocalPalette.current
    var text by remember { mutableStateOf(start) }
    var shown by remember { mutableStateOf(!hidden) }
    AlertDialog(
        close, { TextButton({ close(); go(text) }, enabled = text.isNotBlank()) { Text(action, color = if (text.isBlank()) p.text2 else p.orangeInk) } },
        dismissButton = { TextButton(close) { Text("Cancel", color = p.text) } }, title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, label = { Text(label) }, singleLine = secret || keyboard != null,
            visualTransformation = if (shown) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = if (hidden) ({ TextButton({ shown = !shown }) { Text(if (shown) "Hide" else "Show", color = p.text) } }) else null,
            // An archive's password is no login, so password managers should not offer to save it.
            keyboardOptions = if (keyboard != null) KeyboardOptions(autoCorrectEnabled = false, keyboardType = keyboard) else if (hidden) KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password) else if (secret) KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii) else KeyboardOptions.Default) },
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
            what.files.take(5).forEach { Text(it.name.substringBefore("{{"), Modifier.padding(horizontal = 6.dp), p.text2, style = Type.body, maxLines = if (one == null) 1 else 3, overflow = TextOverflow.MiddleEllipsis) }
            if (what.files.size > 5) Text("and ${what.files.size - 5} more", Modifier.padding(horizontal = 6.dp), p.text2, style = Type.body)
        } else {
            OutlinedTextField(link, { link = it }, Modifier.fillMaxWidth(), label = { Text(if (both) "Link to an NZB or torrent" else if (torrent) "Magnet or torrent link" else "Link to an NZB") }, singleLine = true, keyboardOptions = web)
            Pill("Choose files instead", Modifier.padding(top = 10.dp)) { picker.launch(arrayOf("*/*")) }
            if (both && !(link.isNotBlank() && Incoming(link).torrent)) Row(Modifier.padding(top = 10.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
                Chip("NZB", !torrent, Modifier.weight(1f)) { chosen = false }
                Chip("Torrent", torrent, Modifier.weight(1f)) { chosen = true }
            }
        }
        if (!m.has(kind)) { Text("${kind.label} is not connected. Connect it in Services first.", Modifier.padding(6.dp, 16.dp), p.badText, style = Type.title); return@Sheet }
        if (what.files.size < 2) OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth().padding(top = 12.dp), label = { Text("Name (optional)") }, singleLine = true, keyboardOptions = exact)
        if (!torrent) {
            OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(if (what.files.size > 1) "Archive password for all (optional)" else "Archive password (optional)") }, singleLine = true, keyboardOptions = exact)
            Text("Priority", Modifier.padding(start = 6.dp, top = 18.dp, bottom = 8.dp), p.text, style = Type.section)
            Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(null, -1, 0, 1).forEach { v -> Chip(if (v == null) "Default" else priorityName(v), v == priority, Modifier.weight(1f), tight = true) { priority = v } } }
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
    val context = LocalContext.current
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
    var leaving by remember { mutableStateOf(false) }
    if (leaving) {
        val waiting = m.kept.count { it.parcel.kind == kind }
        Confirm(
            "Disconnect from ${kind.label}?",
            "DUCK forgets its addresses and ${if (kind.sessions) "login" else "API key"}. ${kind.label} itself is not changed." +
                if (waiting > 0) " ${count(waiting)} waiting on the phone to be sent ${if (waiting == 1) "is" else "are"} discarded." else "",
            "Disconnect", { leaving = false },
        ) { m.forget(kind); onDone() }
    }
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
            Text(if (old != null) "Change ${kind.label}" else "Connect to ${kind.label}", Modifier.semantics { heading() }, p.text, style = Type.heading)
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
            Pill(if (trying) "Checking" else if (old != null) "Save" else "Connect", Modifier.fillMaxWidth(), main = true, enabled = !trying, onClick = ::go)
            Pill("Cancel", Modifier.fillMaxWidth(), onClick = onDone)
            if (old != null) TextButton({ leaving = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Disconnect", color = p.badInk) }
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
