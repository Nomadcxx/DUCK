package io.github.nomadcxx.duck

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.util.Locale

/** The front page: what is happening, what is new, and what to add next. */
@Composable
fun Home(m: DuckModel, toNow: () -> Unit, toServices: () -> Unit) {
    val p = LocalPalette.current
    LaunchedEffect(m.links.keys.toSet(), m.tmdb) { m.readHome() }
    var about by rememberSaveable { mutableStateOf<Kind?>(null) }
    val kind = about
    val menu = load(m.tmdb, kind) { if (kind == null) null else m.tmdb?.let { it.genres(kind) to it.providers(kind) } }
    Pull({ m.readHome(again = true)?.join() }) { LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item("about") { Row(Modifier.padding(16.dp, 6.dp), Arrangement.spacedBy(8.dp)) { listOf(null to "For you", Kind.Radarr to "Movies", Kind.Sonarr to "Shows").forEach { (k, name) -> Chip(name, k == about) { about = k } } } }
        if (kind == null && "Status" !in m.hidden && (m.has(Kind.NZBduck) || m.has(Kind.QBittorrent))) item("status") { Status(m, toNow) }
        val h = m.home
        val coming = h.coming.filter { kind == null || it.place.kind == kind }
        val added = h.added.filter { kind == null || it.place.kind == kind }
        val top = h.shelves.firstOrNull { (kind == null || it.kind == kind) && it.name.startsWith("Trending") }?.picks.orEmpty().filter { it.backdrop.isNotEmpty() }.take(6)
        if (top.isNotEmpty() && "Banner" !in m.hidden) item("stage") { Box(Modifier.padding(vertical = 8.dp)) { Stage(m, top) } }
        menu.value?.let { (genres, providers) ->
            item("streaming") { Section("Streaming on"); Strip(providers) { x -> Chip(x.name, false) { m.open(Place.Browse(x.name, kind!!, m.tmdb!!.streamingOn(kind, x.id))) } } }
            item("genres") { Section("Genres"); Strip(genres) { x -> Chip(x.name, false) { m.open(Place.Browse(x.name, kind!!, m.tmdb!!.ofGenre(kind, x.id))) } } }
        }
        if (coming.isNotEmpty() && "Coming up" !in m.hidden) item("coming") {
            Section("Coming up")
            Strip(coming) { d -> Card(d.title, "${shortDay(d.day)}, ${d.detail}", { m.open(d.place) }) { Cover(m, d.place, d.place.kind.tile, WIDE, TALL) } }
        }
        if (added.isNotEmpty() && "Just added" !in m.hidden) item("added") {
            Section("Just added")
            Strip(added) { d -> Card(d.title, d.detail, { m.open(d.place) }) { Cover(m, d.place, d.place.kind.tile, WIDE, TALL) } }
        }
        items(h.shelves.filter { (kind == null || it.kind == kind) && it.name !in m.hidden }, { it.name }) { s ->
            Row(Modifier.fillMaxWidth().padding(top = 8.dp).clickable(onClickLabel = "Show all", role = Role.Button) { m.open(Place.Browse(s.name, s.kind, s.path)) }.heightIn(min = 48.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(s.name, Modifier.weight(1f).semantics { heading() }, p.text, style = Type.section)
                Text("Show all", color = p.text2, style = Type.small)
            }
            Strip(s.picks.take(15)) { x -> PickCard(m, x) }
        }
        if (kind == null && "Space" !in m.hidden && h.disks.isNotEmpty()) item("disks") {
            Section("Space")
            Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(p.low).padding(18.dp, 14.dp), Arrangement.spacedBy(12.dp)) {
                h.disks.forEach { d ->
                    Column {
                        Row { Text(d.path, Modifier.weight(1f), p.text, style = Type.small, maxLines = 1, overflow = TextOverflow.MiddleEllipsis); Text("${size(d.freeSpace)} free", color = p.text2, style = Type.small) }
                        Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(9.dp)).background(p.top)) { Box(Modifier.fillMaxHeight().fillMaxWidth((1f - d.freeSpace.toFloat() / d.totalSpace).coerceIn(0f, 1f)).background(p.text2)) }
                    }
                }
            }
        }
        h.problems.forEach { why -> item(why) { Text(why, Modifier.padding(20.dp, 10.dp), p.text2, style = Type.small) } }
        if (h.reading && h.shelves.isEmpty()) item("reading") { Box(Modifier.fillMaxWidth().padding(40.dp), Alignment.Center) { CircularProgressIndicator(color = p.orange) } }
        if (!m.has(Kind.Sonarr) || !m.has(Kind.Radarr)) item("connect") {
            Column(Modifier.padding(16.dp, 14.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(p.low).padding(18.dp), Arrangement.spacedBy(12.dp)) {
                Text(listOf(Kind.Sonarr, Kind.Radarr).filter { !m.has(it) }.joinToString(" and ") { it.label }.let { "Connect $it" }, color = p.text, style = Type.title)
                Text("Then you can add what you find here, and see what is coming up and what just arrived.", color = p.text2, style = Type.body)
                Pill("Open Services", main = true, onClick = toServices)
            }
        }
        if (h.shelves.any { it.credit.isNotEmpty() }) item("credit") { Text(h.shelves.first { it.credit.isNotEmpty() }.credit, Modifier.padding(20.dp, 14.dp), p.text2, style = Type.small) }
    } }
}

private val WIDE = 112.dp
private val TALL = 168.dp

@Composable
private fun Status(m: DuckModel, open: () -> Unit) {
    val p = LocalPalette.current
    val items = m.live.queue?.items.orEmpty()
    val speed = (m.live.queue?.speed ?: 0) + m.torrents.sumOf { it.dlspeed }
    val needs = items.count { it.needsPassword } + m.arr.values.sumOf { a -> a.queue.count { it.stuck } } + m.torrents.count { it.broken } + m.tasks.size
    val busy = items.size + m.torrents.size
    Row(Modifier.padding(16.dp, 6.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(p.low).clickable(onClickLabel = "Open Now", role = Role.Button, onClick = open).padding(18.dp, 14.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(if (busy == 0) "Nothing downloading" else if (m.live.queue?.paused == true) "Queue is paused" else if (speed > 0) "${size(speed)}/s" else "Waiting", color = p.text, style = Type.title)
            Text(if (busy == 0) "The queue is empty" else "${count(busy)} in the queue", color = p.text2, style = Type.small)
        }
        if (needs > 0) Text(if (needs == 1) "1 needs you" else "$needs need you", Modifier.clip(RoundedCornerShape(12.dp)).background(p.goldBg).padding(12.dp, 8.dp), p.onGold, style = Type.label)
        else Sparkline(m.live.speeds, Modifier.width(96.dp).height(36.dp))
    }
}

@Composable
private fun <T> Strip(list: List<T>, card: @Composable (T) -> Unit) =
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) { items(list) { card(it) } }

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

/** One whole list. TMDB's go on for as long as there is more. */
@Composable
fun BrowsePage(m: DuckModel, place: Place.Browse) {
    val first = remember { m.home.shelves.find { it.name == place.name && it.path == place.path }?.picks.orEmpty() }
    var picks by remember { mutableStateOf(if (place.path.isEmpty()) first else emptyList()) }
    var next by remember { mutableIntStateOf(if (place.path.isEmpty()) 0 else 1) }
    var problem by remember { mutableStateOf<String?>(null) }
    var round by remember { mutableIntStateOf(0) }
    val grid = rememberLazyGridState()
    val near by remember { derivedStateOf { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= picks.size - 9 } }
    LaunchedEffect(near, next, round) {
        if (next == 0 || !near) return@LaunchedEffect
        problem = attempt {
            val (more, goesOn) = m.tmdb?.page(place.path, place.kind, next) ?: return@attempt
            // Popularity moves while paging, so a title can come twice.
            picks = (picks + more).distinctBy { it.tmdb }
            next = if (goesOn) next + 1 else 0
        }
    }
    PageTop(m, place.name)
    LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.fillMaxSize(), grid, PaddingValues(16.dp, 4.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(picks) { x -> BoxWithConstraints { PickCard(m, x, maxWidth) } }
        if (problem != null || next > 0) item("more", { GridItemSpan(maxLineSpan) }) { Waiting(Loaded(null, problem) { round++ }, "Reading more") }
        else if (picks.isEmpty()) item("none", { GridItemSpan(maxLineSpan) }) { Empty("Nothing here", "This list is empty right now.") }
    }
}

@Composable
fun PickGrid(m: DuckModel, picks: List<Pick>) = LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    items(picks) { x -> BoxWithConstraints { PickCard(m, x, maxWidth) } }
}

/** The top of a list, large, one at a time. */
@Composable
private fun Stage(m: DuckModel, picks: List<Pick>) {
    val pages = androidx.compose.foundation.pager.rememberPagerState { picks.size }
    androidx.compose.foundation.pager.HorizontalPager(pages, contentPadding = PaddingValues(horizontal = 16.dp), pageSpacing = 10.dp,
        // Two or more side by side where one would fill the screen.
        pageSize = if (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 600) androidx.compose.foundation.pager.PageSize.Fill else androidx.compose.foundation.pager.PageSize.Fixed(300.dp)) { n ->
        val x = picks[n]
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(24.dp)).clickable(role = Role.Button) { m.open(Place.Preview(x)) }) {
            Poster(x.backdrop, null, x.backdrop, x.kind.tile, Modifier.fillMaxSize())
            // Dark in both themes, because the words sit on the picture.
            Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(0.35f to androidx.compose.ui.graphics.Color.Transparent, 1f to androidx.compose.ui.graphics.Color(0xE6111318))))
            Column(Modifier.align(Alignment.BottomStart).padding(18.dp, 14.dp)) {
                Text(x.title, color = androidx.compose.ui.graphics.Color(0xFFF1F4F9), style = Type.heading, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(x.facts(m), color = androidx.compose.ui.graphics.Color(0xFFD3DAE5), style = Type.small)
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
        items(work) { x -> BoxWithConstraints { PickCard(m, x, maxWidth) } }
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
                items(d.credits.cast.take(20)) { c -> Card(c.name, c.character, { m.open(Place.Person(c.id, c.name)) }, 88.dp) { Poster(tmdbPicture(c.photo, "w185"), null, "face${c.id}", "", Modifier.size(88.dp, 116.dp)) } }
            }
        }
        val like = d.recommendations.results.filter { it.poster.isNotEmpty() }
        if (like.isNotEmpty()) {
            Text("More like this", Modifier.padding(top = 18.dp, bottom = 10.dp), p.text, style = Type.section)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) { items(like) { PickCard(m, it.pick(kind)) } }
        }
    }
}

@Composable
fun PreviewPage(m: DuckModel, x: Pick) {
    val p = LocalPalette.current
    val context = LocalContext.current
    var adding by remember { mutableStateOf<Found?>(null) }
    var looking by remember { mutableStateOf(false) }
    val detail = load(x.tmdb, m.tmdb) { if (x.tmdb > 0) m.tmdb?.detail(x.kind, x.tmdb) else null }.value
    val mine = m.owned(x)
    val genres = x.genres.ifEmpty { detail?.genres.orEmpty().map { it.name } }
    val made = x.made.ifEmpty { (if (x.kind == Kind.Sonarr) detail?.networks else detail?.studios)?.firstOrNull()?.name.orEmpty() }
    val minutes = if (x.minutes > 0) x.minutes else detail?.let { if (it.runtime > 0) it.runtime else it.episodeRuntime.firstOrNull() } ?: 0
    val trailer = x.trailer.ifEmpty { detail?.trailer.orEmpty() }
    PageTop(m, "")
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
            !m.has(x.kind) -> Text("Connect ${x.kind.label} in Services to add this.", color = p.badText, style = Type.title)
            else -> Pill(if (looking) "Looking it up" else if (x.owned) "Open in your library" else "Add to ${x.kind.label}", Modifier.fillMaxWidth(), main = true, enabled = !looking) {
                looking = true
                m.lookUp(x) { looking = false; if (it != null) if (it.title.id > 0) m.open(Place.OfTitle(x.kind, it.title.id)) else adding = it }
            }
        }
        if (trailer.isNotEmpty()) Pill("Watch the trailer", Modifier.fillMaxWidth()) {
            try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=" + Uri.encode(trailer)))) } catch (_: android.content.ActivityNotFoundException) { m.notice = Notice("There is no app to play it.") }
        }
        if (x.overview.isNotEmpty()) Text(x.overview, color = p.text2, style = Type.body)
        if (detail != null) More(m, x.kind, detail)
    }
    adding?.let { f -> AddTitle(m, x.kind, f, { adding = null }) { adding = null } }
}
