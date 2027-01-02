package io.github.nomadcxx.duck

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import java.time.LocalDate
import java.util.Locale

fun DuckModel.homeRows(): List<String> {
    val lists = tmdb?.shelves(LocalDate.now())?.map { it.first }
        ?: listOf("Trending movies", "New shows", "Popular movies", "Popular on TV this week")
    val tmdbRows = if (tmdb != null) listOf("Streaming on", "Genres") else emptyList()
    val defaults = listOf("Banner", LIBRARY) + tmdbRows + listOf("Coming up", "Just added") +
        lists + RECOMMENDED + home.shelves.map { it.name } + listOf("Status", "Server health", "Space")
    return defaults.orderedBy(layout.rows.withLibrary())
}

const val LIBRARY = "Your library"

/** An order saved before this row existed gets it near the top, not at the very end. */
fun List<String>.withLibrary() = if (isEmpty() || LIBRARY in this) this else toMutableList().apply { add(indexOf("Banner") + 1, LIBRARY) }

@Composable
private fun HomeFilterBar(kind: Kind?, books: Boolean, hasBooks: Boolean, choose: (Kind?) -> Unit, chooseBooks: () -> Unit) {
    val fontScale = LocalDensity.current.fontScale
    val narrow = LocalWindowInfo.current.containerDpSize.width < 360.dp
    val scroll = hasBooks && (fontScale >= 1.3f || narrow)
    val base = Modifier.padding(horizontal = 16.dp, vertical = 2.dp).selectableGroup()
    if (scroll) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).then(base), Arrangement.spacedBy(8.dp)) {
            listOf(null to "For you", Kind.Radarr to "Movies", Kind.Sonarr to "Shows").forEach { (k, name) ->
                Chip(name, !books && k == kind, slim = true) { choose(k) }
            }
            if (hasBooks) Chip("Books", books, slim = true, pick = chooseBooks)
        }
    } else {
        Row(Modifier.fillMaxWidth().then(base), Arrangement.spacedBy(8.dp)) {
            listOf(null to "For you", Kind.Radarr to "Movies", Kind.Sonarr to "Shows").forEach { (k, name) ->
                Chip(name, !books && k == kind, Modifier.weight(1f), tight = true, slim = true) { choose(k) }
            }
            if (hasBooks) Chip("Books", books, Modifier.weight(1f), tight = true, slim = true, pick = chooseBooks)
        }
    }
}

/** The front page: what is trending, coming up, newly added, and what to add next. */
@Composable
fun Home(m: DuckModel, kind: Kind?, books: Boolean = false, choose: (Kind?) -> Unit, chooseBooks: () -> Unit = {}, edit: () -> Unit, toTab: (Tab) -> Unit) {
    val p = LocalPalette.current
    val hasBooks = m.abookReady
    if (books && hasBooks) {
        Column(Modifier.fillMaxSize()) {
            HomeFilterBar(kind, books = true, hasBooks = true, choose = choose, chooseBooks = chooseBooks)
            AudiobooksFeed(m)
        }
        return
    }
    LaunchedEffect(m.links.keys.toSet(), m.tmdb) { m.readHome() }
    val source = m.tmdb
    val menu = load(source, kind) { if (kind == null) null else source?.let { it.genres(kind) to it.providers(kind) } }
    val width = if (m.layout.compact) 88.dp else WIDE
    val height = width * 1.5f
    val kinds = listOf(Kind.Radarr, Kind.Sonarr).filter { m.has(it) && (kind == null || it == kind) }
    val titles = kinds.map { it to m.library[it].orEmpty() }
    val newest = remember(titles) { titles.flatMap { (k, all) -> all.map { k to it } }.sortedByDescending { it.second.added }.take(15) }
    Pull({ m.readHome(again = true)?.join() }) { LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item("about") {
            HomeFilterBar(kind, books = false, hasBooks = hasBooks, choose = choose, chooseBooks = chooseBooks)
        }
        val h = m.home
        val coming = h.coming.filter { kind == null || it.place.kind == kind }
        val added = h.added.filter { kind == null || it.place.kind == kind }
        val top = h.shelves.firstOrNull { (kind == null || it.kind == kind) && it.name.startsWith("Trending") }?.picks.orEmpty().filter { it.backdrop.isNotEmpty() }.take(6)
        val shelves = h.shelves.filter { kind == null || it.kind == kind }.associateBy { it.name }
        if (menu.problem != null) item("menuError") { Waiting(menu, "") }
        for (name in m.homeRows() - m.hidden) when (name) {
            "Banner" -> if (top.isNotEmpty()) item(name) { Box(Modifier.padding(top = 4.dp, bottom = 8.dp)) { Stage(m, top) } }
            LIBRARY -> if (newest.isNotEmpty()) item(name) {
                ShelfHeader(name) { m.open(Place.Library(kind?.many.orEmpty())) }
                Strip(newest, key = { "${it.first}:${it.second.id}" }) { (k, t) ->
                    val place = Place.OfTitle(k, t.id)
                    Card(t.title, t.says(k), { m.open(place) }, width) { Cover(m, place, k.tile, width, height) }
                }
            }
            "Streaming on" -> if (source != null && kind != null) menu.value?.second?.let { providers ->
                item(name) {
                    Section(name)
                    Strip(providers, key = { it.id }) { x ->
                        Chip(x.name, false, role = Role.Button) { m.open(Place.Browse(x.name, kind, source.streamingOn(kind, x.id))) }
                    }
                }
            }
            "Genres" -> if (source != null && kind != null) menu.value?.first?.let { genres ->
                item(name) {
                    Section(name)
                    Strip(genres, key = { it.id }) { x ->
                        Chip(x.name, false, role = Role.Button) { m.open(Place.Browse(x.name, kind, source.ofGenre(kind, x.id))) }
                    }
                }
            }
            "Coming up", "Just added" -> {
                val dates = if (name == "Coming up") coming else added
                if (dates.isNotEmpty()) item(name) {
                    Section(name)
                    Strip(dates, key = { "${it.place.kind}:${it.place.id}:${it.day}:${it.detail}" }) { d ->
                        val info = if (name == "Coming up") "${shortDay(d.day)}, ${d.detail}" else d.detail
                        Card(d.title, info, { m.open(d.place) }, width) { Cover(m, d.place, d.place.kind.tile, width, height) }
                    }
                }
            }
            // Isolated composable items so 2s queue/torrent polling never recomposes the entire Home LazyColumn.
            "Status" -> if (kind == null && (m.has(Kind.NZBduck) || m.has(Kind.QBittorrent))) {
                item(name) { HomeStatusSection(m, toTab) }
            }
            "Server health" -> if (kind == null) {
                item(name) { HomeHealthSection(m) { toTab(Tab.Settings) } }
            }
            "Space" -> if (kind == null && h.disks.isNotEmpty()) item(name) { Space(h.disks) }
            else -> shelves[name]?.let { s -> item(name) {
                ShelfHeader(name) { m.open(Place.Browse(name, s.kind, s.path)) }
                Strip(s.picks.take(15), key = { "${it.kind}:${it.tmdb}:${it.tvdb}:${it.title}" }) { x -> PickCard(m, x, width) }
            } }
        }
        h.problems.forEach { why -> item(why) { Text(why, Modifier.padding(20.dp, 10.dp), p.text2, style = Type.small) } }
        if (h.reading && h.shelves.isEmpty()) item("reading") { Box(Modifier.fillMaxWidth().padding(40.dp), Alignment.Center) { CircularProgressIndicator(color = p.orange) } }
        if (!m.has(Kind.Sonarr) || !m.has(Kind.Radarr)) item("connect") {
            Column(Modifier.padding(16.dp, 14.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(p.low).padding(18.dp), Arrangement.spacedBy(12.dp)) {
                Text(listOf(Kind.Sonarr, Kind.Radarr).filter { !m.has(it) }.joinToString(" and ") { it.label }.let { "Connect $it" }, color = p.text, style = Type.title)
                Text("Then you can add what you find here, and see what is coming up and what just arrived.", color = p.text2, style = Type.body)
                Pill("Open Settings", main = true) { toTab(Tab.Settings) }
            }
        }
        if (h.shelves.isNotEmpty() || coming.isNotEmpty() || added.isNotEmpty() || h.disks.isNotEmpty()) {
            item("customise") { Box(Modifier.padding(16.dp, 12.dp)) { SheetRow(Icons.tune, "Customise Home", onClick = edit) } }
        }
        if (h.shelves.any { it.credit.isNotEmpty() }) item("credit") { Text(h.shelves.first { it.credit.isNotEmpty() }.credit, Modifier.padding(20.dp, 14.dp), p.text2, style = Type.small) }
    } }
}

private val WIDE = 112.dp

@Composable
private fun HomeHealthSection(m: DuckModel, open: () -> Unit) {
    val issues = m.arr.toSortedMap().flatMap { (k, a) -> a.health.filter { it.type != "ok" }.map { k.label to it.message } }
    if (issues.isEmpty()) return
    HealthCard(issues, open)
}

@Composable
private fun HealthCard(issues: List<Pair<String, String>>, open: () -> Unit) {
    val p = LocalPalette.current
    val (who, msg) = issues.first()
    Section("Server health")
    Row(
        Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(p.low)
            .clickable(onClickLabel = "Open Settings", role = Role.Button, onClick = open)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Icon(Icons.warn, null, Modifier.size(20.dp), p.gold)
        Column(Modifier.weight(1f)) {
            Text(if (issues.size == 1) "$who health notice" else "${issues.size} server health notices", color = p.text, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (msg.isNotEmpty()) Text(msg, color = p.text2, style = Type.small, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.next, null, Modifier.size(18.dp), p.text2)
    }
}

@Composable
private fun Space(disks: List<Disk>) {
    val p = LocalPalette.current
    Section("Space")
    Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(p.low).padding(18.dp, 14.dp), Arrangement.spacedBy(12.dp)) {
        disks.forEach { d ->
            Column {
                Row { Text(d.path, Modifier.weight(1f), p.text, style = Type.small, maxLines = 1, overflow = TextOverflow.MiddleEllipsis); Text("${size(d.freeSpace)} free", color = p.text2, style = Type.small) }
                Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(9.dp)).background(p.top)) { Box(Modifier.fillMaxHeight().fillMaxWidth((1f - d.freeSpace.toFloat() / d.totalSpace).coerceIn(0f, 1f)).background(p.text2)) }
            }
        }
    }
}

@Composable
private fun HomeStatusSection(m: DuckModel, open: (Tab) -> Unit) {
    val items = m.live.queue?.items.orEmpty()
    val needs = items.count { it.needsPassword } + m.arr.values.sumOf { a -> a.queue.count { it.stuck } } + m.torrents.count { it.broken } + m.tasks.size
    val activeDownloads = items.size + m.torrents.size > 0 || m.live.queue?.paused == true || needs > 0
    if (!activeDownloads) return
    Status(m, open)
}

@Composable
private fun Status(m: DuckModel, open: (Tab) -> Unit) {
    val p = LocalPalette.current
    val hasNzb = m.has(Kind.NZBduck)
    val hasTor = m.has(Kind.QBittorrent)
    val items = m.live.queue?.items.orEmpty()
    val nzbSpeed = m.live.queue?.speed ?: 0
    val torSpeed = m.torrents.sumOf { it.dlspeed }
    val speed = nzbSpeed + torSpeed
    val needs = items.count { it.needsPassword } + m.arr.values.sumOf { a -> a.queue.count { it.stuck } } + m.torrents.count { it.broken } + m.tasks.size
    val busy = items.size + m.torrents.size
    val target = when {
        hasTor && !hasNzb -> Tab.Torrents
        hasNzb && !hasTor -> Tab.Usenet
        (torSpeed > 0 || m.torrents.isNotEmpty()) && items.isEmpty() && nzbSpeed == 0L -> Tab.Torrents
        else -> Tab.Usenet
    }
    val subtitle = when {
        busy == 0 -> if (hasNzb && hasTor) "Usenet and torrents are idle" else "The queue is empty"
        items.isNotEmpty() && m.torrents.isNotEmpty() -> "Usenet ${items.size} · Torrents ${m.torrents.size}"
        m.torrents.isNotEmpty() -> "${count(m.torrents.size)} in Torrents"
        else -> "${count(items.size)} in Usenet"
    }
    Section("Downloads")
    Row(
        Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(p.low)
            .clickable(onClickLabel = "Open ${target.label}", role = Role.Button) { open(target) }
            .padding(16.dp, 12.dp),
        Arrangement.spacedBy(14.dp),
        Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(if (busy == 0) "Attention needed" else if (m.live.queue?.paused == true && torSpeed == 0L) "Queue is paused" else if (speed > 0) "${size(speed)}/s" else "Waiting", color = p.text, style = Type.title)
            Text(subtitle, color = p.text2, style = Type.small)
        }
        if (needs > 0) Text(if (needs == 1) "1 needs you" else "$needs need you", Modifier.clip(RoundedCornerShape(12.dp)).background(p.goldBg).padding(12.dp, 8.dp), p.onGold, style = Type.label)
        else Sparkline(m.live.speeds, Modifier.width(88.dp).height(32.dp))
    }
}

@Composable
private fun <T> Strip(list: List<T>, key: ((T) -> Any)? = null, card: @Composable (T) -> Unit) {
    val state = rememberLazyListState()
    // Each service answers in its own time. Without this, an earlier card that comes late lands out of sight on the left.
    var moved by rememberSaveable { mutableStateOf(false) }
    val dragged by state.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragged) { if (dragged) moved = true }
    LaunchedEffect(list.firstOrNull()?.let { key?.invoke(it) }) { if (!moved) state.scrollToItem(0) }
    LazyRow(state = state, contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (key != null) items(list, key = key) { card(it) } else items(list) { card(it) }
    }
}

@Composable
private fun Card(title: String, detail: String, open: () -> Unit, width: Dp = WIDE, art: @Composable () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.width(width).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = open)) {
        art()
        Text(title, Modifier.padding(start = 3.dp, top = 6.dp), p.text, style = Type.tab, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(detail, Modifier.padding(start = 3.dp, bottom = 3.dp), p.text2, style = Type.small, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PickCard(m: DuckModel, x: Pick, width: Dp = WIDE) =
    Card(x.title, x.facts(m), { m.open(Place.Preview(x)) }, width) {
        Poster(x.poster, null, x.poster, x.kind.tile, Modifier.size(width, width * 1.5f))
    }

private fun rated(r: Double) = String.format(Locale.US, "%.1f", r)

private fun shortDay(d: LocalDate): String = when (d) {
    LocalDate.now() -> "Today"
    LocalDate.now().plusDays(1) -> "Tomorrow"
    else -> d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Locale.UK)
}

/** How far a list had been read. */
private class Browsed(val picks: List<Pick>, val next: Int)

/** One whole list. TMDB's go on for as long as there is more. */
@Composable
fun BrowsePage(m: DuckModel, place: Place.Browse) {
    val first = remember { m.home.shelves.find { it.name == place.name && it.path == place.path }?.picks.orEmpty() }
    val memory = LocalPageMemory.current
    val before = remember { memory?.get("browse") as? Browsed }
    var picks by remember { mutableStateOf(before?.picks ?: if (place.path.isEmpty()) first else emptyList()) }
    var next by remember { mutableIntStateOf(before?.next ?: if (place.path.isEmpty()) 0 else 1) }
    var problem by remember { mutableStateOf<String?>(null) }
    var round by remember { mutableIntStateOf(0) }
    val grid = rememberLazyGridState()
    val near by remember { derivedStateOf { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= picks.size - 9 } }
    LaunchedEffect(near, next, round) {
        if (next == 0 || !near) return@LaunchedEffect
        problem = null
        problem = attempt {
            val (more, goesOn) = m.tmdb?.page(place.path, place.kind, next) ?: return@attempt
            // Popularity moves while paging, so a title can come twice.
            picks = (picks + more).distinctBy { it.tmdb }
            next = if (goesOn) next + 1 else 0
            memory?.put("browse", Browsed(picks, next))
        }
    }
    PageTop(m, place.name)
    LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.fillMaxSize(), grid, PaddingValues(16.dp, 4.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(picks, key = { "${it.kind}:${it.tmdb}:${it.tvdb}:${it.title}" }) { x -> BoxWithConstraints { PickCard(m, x, maxWidth) } }
        if (problem != null || next > 0) item("more", { GridItemSpan(maxLineSpan) }) { Waiting(Loaded(null, problem) { round++ }, "Reading more") }
        else if (picks.isEmpty()) item("none", { GridItemSpan(maxLineSpan) }) { Empty("Nothing here", "This list is empty right now.") }
    }
}

@Composable
fun PickGrid(m: DuckModel, picks: List<Pick>) = LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    items(picks, key = { "${it.kind}:${it.tmdb}:${it.tvdb}:${it.title}" }) { x -> BoxWithConstraints { PickCard(m, x, maxWidth) } }
}

/** The top of a list, large, one at a time. */
@Composable
private fun Stage(m: DuckModel, picks: List<Pick>) {
    val pages = androidx.compose.foundation.pager.rememberPagerState { picks.size }
    Lights(picks.getOrNull(pages.currentPage)?.backdrop.orEmpty())
    androidx.compose.foundation.pager.HorizontalPager(pages, contentPadding = PaddingValues(horizontal = 16.dp), pageSpacing = 10.dp,
        // Two or more side by side where one would fill the screen.
        pageSize = if (LocalWindowInfo.current.containerDpSize.width < 600.dp) androidx.compose.foundation.pager.PageSize.Fill else androidx.compose.foundation.pager.PageSize.Fixed(300.dp)) { n ->
        val x = picks[n]
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(24.dp)).clickable(role = Role.Button) { m.open(Place.Preview(x)) }) {
            Poster(x.backdrop, null, x.backdrop, x.kind.tile, Modifier.fillMaxSize())
            // Dark in both themes, because the words sit on the picture.
            Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color(0xE6111318))))
            Row(Modifier.padding(14.dp).clip(RoundedCornerShape(16.dp)).background(Color(0xD9111318)).padding(10.dp, 6.dp),
                Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                Icon(if (x.kind == Kind.Sonarr) Icons.tv else Icons.film, null, Modifier.size(16.dp), Color.White)
                Text("Trending ${x.kind.one}", color = Color.White, style = Type.tab)
            }
            Column(Modifier.align(Alignment.BottomStart).padding(18.dp, 14.dp)) {
                Text(x.title, color = Color(0xFFF1F4F9), style = Type.heading, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(x.facts(m), Modifier.weight(1f), Color(0xFFF1F4F9), style = Type.small)
                    if (picks.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        repeat(picks.size) { i ->
                            Box(Modifier.size(if (i == n) 16.dp else 6.dp, 6.dp).clip(RoundedCornerShape(3.dp))
                                .background(if (i == n) Obsidian.orange else Color.White.copy(alpha = .6f)))
                        }
                    }
                }
            }
        }
    }
}
private fun Pick.facts(m: DuckModel) = if (owned || m.owned(this) != null) "In library" else listOf(if (year > 0) "$year" else "", if (rating > 0) "★ ${rated(rating)}" else "").filter { it.isNotEmpty() }.joinToString("  ")

@Composable
fun PersonPage(m: DuckModel, id: Long, name: String) {
    val p = LocalPalette.current
    val read = load(id) { m.tmdb?.person(id) }
    PageTop(m, name)
    val who = read.value
    if (who == null) { Waiting(read, "Reading their work"); return }
    val work = remember(who) { who.credits.cast.filter { it.poster.isNotEmpty() && it.type in setOf("movie", "tv") }.distinctBy { it.type to it.id }.sortedByDescending { it.popularity }.map { it.pick(if (it.type == "tv") Kind.Sonarr else Kind.Radarr) } }
    LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (who.biography.isNotEmpty()) item("bio", { GridItemSpan(maxLineSpan) }) { Text(who.biography, color = p.text2, style = Type.body, maxLines = 6, overflow = TextOverflow.Ellipsis) }
        items(work, key = { "${it.kind}:${it.tmdb}:${it.title}" }) { x -> BoxWithConstraints { PickCard(m, x, maxWidth) } }
    }
}

/** Where it streams, who is in it, and what is like it. Needs a TMDB key. */
@Composable
fun More(m: DuckModel, kind: Kind, d: TmdbDetail) {
    val p = LocalPalette.current
    val on = m.tmdb?.streaming(d).orEmpty()
    Column {
        if (on.isNotEmpty()) Text("Streaming on ${on.joinToString(", ")}", color = p.text, style = Type.body)
        if (d.credits.cast.isNotEmpty()) {
            Text("Cast", Modifier.padding(top = 18.dp, bottom = 10.dp), p.text, style = Type.section)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(d.credits.cast.take(20), key = { it.id }) { c -> Card(c.name, c.character, { m.open(Place.Person(c.id, c.name)) }, 88.dp) { Poster(tmdbPicture(c.photo, "w185"), null, "face${c.id}", "", Modifier.size(88.dp, 116.dp)) } }
            }
        }
        val like = d.recommendations.results.filter { it.poster.isNotEmpty() }
        if (like.isNotEmpty()) {
            Text("More like this", Modifier.padding(top = 18.dp, bottom = 10.dp), p.text, style = Type.section)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(like, key = { "${it.id}:${it.title}" }) { PickCard(m, it.pick(kind)) }
            }
        }
    }
}

@Composable
fun PreviewPage(m: DuckModel, x: Pick) {
    val p = LocalPalette.current
    val context = LocalContext.current
    var looking by rememberSaveable { mutableStateOf(false) }
    val read = load(x.tmdb, m.tmdb) { if (x.tmdb > 0) m.tmdb?.detail(x.kind, x.tmdb) else null }
    val detail = read.value
    val tvdb = x.tvdb.takeIf { it > 0 } ?: detail?.ids?.tvdb ?: 0
    val mine = m.owned(x.copy(tvdb = tvdb))
    // Reuse the preview's TVDB mapping. Leaving the preview cancels the lookup.
    val waitingForId = x.kind == Kind.Sonarr && tvdb == 0L && x.tmdb > 0 && m.tmdb != null && detail == null && read.problem == null
    LaunchedEffect(looking, waitingForId) {
        if (!looking || waitingForId) return@LaunchedEffect
        val problem = attempt {
            val f = m.api(x.kind)?.findById(if (x.kind == Kind.Sonarr) tvdb else x.tmdb)
            if (f == null) m.open(Place.Find(x.kind, x.title)) else m.select(f)
        }
        if (problem != null) m.notice = Notice(problem)
        looking = false
    }
    val genres = x.genres.ifEmpty { detail?.genres.orEmpty().map { it.name } }
    val made = x.made.ifEmpty { (if (x.kind == Kind.Sonarr) detail?.networks else detail?.studios)?.firstOrNull()?.name.orEmpty() }
    val minutes = if (x.minutes > 0) x.minutes else detail?.let { if (it.runtime > 0) it.runtime else it.episodeRuntime.firstOrNull() } ?: 0
    val trailer = x.trailer.ifEmpty { detail?.trailer.orEmpty() }
    PageTop(m, if (x.kind == Kind.Sonarr) "Show" else "Movie", x.kind)
    Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp, 0.dp, 20.dp, 28.dp), Arrangement.spacedBy(14.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Poster(x.poster, null, x.poster, x.kind.tile, Modifier.size(120.dp, 180.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(x.title, Modifier.semantics { heading() }, p.text, style = Type.heading)
                Text(listOf(if (x.year > 0) "${x.year}" else "", made, if (minutes > 0) "$minutes min" else "").filter { it.isNotEmpty() }.joinToString(", "), color = p.text2, style = Type.body)
                if (x.rating > 0) Text("★ ${rated(x.rating)}", color = p.text, style = Type.title)
                Text(genres.take(3).joinToString(", "), color = p.text2, style = Type.small)
            }
        }
        when {
            mine != null -> Pill("Open in your library", Modifier.fillMaxWidth(), main = true) { m.open(Place.OfTitle(x.kind, mine.id)) }
            !m.has(x.kind) -> Text("Connect ${x.kind.label} in Settings to add this.", color = p.badText, style = Type.title)
            else -> Pill(if (looking) "Looking it up" else if (x.owned) "Open in your library" else "Add to ${x.kind.label}", Modifier.fillMaxWidth(), main = true, enabled = !looking) {
                looking = true
            }
        }
        if (trailer.isNotEmpty()) Pill("Watch the trailer", Modifier.fillMaxWidth()) {
            try { context.startActivity(Intent(Intent.ACTION_VIEW, ("https://www.youtube.com/watch?v=" + Uri.encode(trailer)).toUri())) } catch (_: android.content.ActivityNotFoundException) { m.notice = Notice("There is no app to play it.") }
        }
        if (x.overview.isNotEmpty()) Text(x.overview, color = p.text2, style = Type.body)
        if (detail != null) More(m, x.kind, detail)
    }
}
