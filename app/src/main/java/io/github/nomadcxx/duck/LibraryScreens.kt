package io.github.nomadcxx.duck

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.ZoneId

val Kind.many get() = if (this == Kind.Sonarr) "Shows" else "Movies"
val Kind.one get() = if (this == Kind.Sonarr) "show" else "movie"
/** Picks the right stand-in picture. */
val Kind.tile get() = if (this == Kind.Sonarr) "tv" else "movies"
private val COMING = "Coming up"

@Composable
fun Library(m: DuckModel, connect: (Kind) -> Unit, show: (Over) -> Unit) {
    val p = LocalPalette.current
    val kinds = listOf(Kind.Sonarr, Kind.Radarr).filter { m.has(it) }
    if (kinds.isEmpty()) {
        Empty("No library connected", "Connect Sonarr for shows or Radarr for movies.")
        Row(Modifier.padding(horizontal = 32.dp), Arrangement.spacedBy(8.dp)) { listOf(Kind.Sonarr, Kind.Radarr).forEach { k -> Pill(k.label, Modifier.weight(1f), main = true) { connect(k) } } }
        return
    }
    var tab by rememberSaveable { mutableStateOf(kinds.first().many) }
    val kind = kinds.find { it.many == tab }
    val pages = listOf(COMING, "On the way", "Wanted") + if (Kind.Radarr in kinds) listOf("Collections") else emptyList()
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp), Arrangement.spacedBy(8.dp)) {
        (kinds.map { it.many } + pages).forEach { t -> Chip(t, t == tab || t == COMING && kind == null && tab !in pages) { tab = t } }
    }
    if (kind == null) { when (tab) { "Wanted" -> Wanted(m, kinds); "On the way" -> Arriving(m, kinds, show); "Collections" -> Collections(m); else -> Coming(m, kinds) }; return }
    Offline(m, kind) { connect(kind) }
    var words by rememberSaveable(kind) { mutableStateOf("") }
    var filter by rememberSaveable(kind) { mutableStateOf("All") }
    val read = load(kind, m.links[kind]?.connection) { m.readLibrary(kind)?.let { throw Unreachable(it) }; true }
    val all = m.library[kind]
    if (all == null) { Waiting(read, "Reading your ${kind.many.lowercase()}"); return }
    var order by rememberSaveable(kind) { mutableStateOf(TitleOrder.Name) }
    var sorting by remember { mutableStateOf(false) }
    val shown = remember(all, words, filter, order) {
        all.filter { t -> t.title.contains(words.trim(), true) && when (filter) { "Missing" -> t.wanting(kind); "Complete" -> t.whole(kind); "Running" -> t.status == "continuing"; "Ended" -> t.status == "ended"; "Not monitored" -> !t.monitored; else -> true } }.inOrder(order)
    }
    Pull({ m.readLibrary(kind, again = true)?.let { m.notice = Notice(it) } }) { LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        item("tools", { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    OutlinedTextField(words, { words = it }, Modifier.weight(1f), placeholder = { Text("Filter ${all.size} ${kind.many.lowercase()}") }, singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
                    Square(Icons.tune, "Sort") { sorting = true }
                    Square(Icons.plus, "Add a ${kind.one}", main = true) { m.open(Place.Find(kind)) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) { (listOf("All", "Missing", "Complete") + (if (kind == Kind.Sonarr) listOf("Running", "Ended") else emptyList()) + "Not monitored").forEach { f -> Chip(f, f == filter) { filter = f } } }
            }
        }
        items(shown, { it.id }) { t ->
            Column(Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { m.open(Place.OfTitle(kind, t.id)) }) {
                BoxWithConstraints { Cover(m, Place.OfTitle(kind, t.id), kind.tile, maxWidth, maxWidth * 1.5f) }
                Text(t.title, Modifier.padding(start = 3.dp, top = 6.dp), p.text, style = Type.tab, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(t.says(kind), Modifier.padding(start = 3.dp, bottom = 3.dp), if (t.wanting(kind)) p.badText else p.text2, style = Type.small, maxLines = 1)
            }
        }
        if (shown.isEmpty()) item("none", { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { Empty("Nothing matches", "Change the filter, or tap + to add a ${kind.one}.") }
    } }
    if (sorting) Sheet({ sorting = false }) {
        SheetTitle("Sort by")
        TitleOrder.entries.filter { it != TitleOrder.Next || kind == Kind.Sonarr }.forEach { o -> Choice(o.label, o == order) { order = o; sorting = false } }
        SheetRow(Icons.retry, "Check the feeds for new releases") { sorting = false; m.act(kind, "${kind.label} is checking its feeds") { rss() } }
    }
}

@Composable
private fun Coming(m: DuckModel, kinds: List<Kind>) {
    val p = LocalPalette.current
    var month by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.padding(16.dp, 0.dp, 16.dp, 4.dp), Arrangement.spacedBy(8.dp)) { Toggle("List", !month) { month = false }; Toggle("Month", month) { month = true } }
    if (month) { Month(m, kinds); return }
    val today = LocalDate.now()
    val read = load(kinds, today) { m.coming(kinds.mapNotNull { m.api(it) }, today.minusDays(7), today.plusDays(28)).groupBy { it.day } }
    val days = read.value
    if (days == null) { Waiting(read, "Reading the calendar"); return }
    if (days.isEmpty()) { Empty("Nothing coming up", "No monitored episode or movie comes out in the next four weeks."); return }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        days.forEach { (d, list) ->
            item("d$d") { Section(if (d == today.plusDays(1)) "Tomorrow" else day(d.atTime(12, 0).atZone(ZoneId.systemDefault()).toEpochSecond()), count(list.size)) }
            itemsIndexed(list) { n, x ->
                GroupedRow(n, list.size) {
                    DatedRow(m, x)
                }
            }
        }
    }
}

@Composable
fun DatedRow(m: DuckModel, x: Dated) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { m.open(x.place) }.padding(14.dp, 10.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
        Cover(m, x.place, x.place.kind.tile)
        Column(Modifier.weight(1f)) {
            Text(x.title, color = p.text, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(x.detail, color = p.text2, style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(x.state, color = if (x.bad) p.badText else p.text2, style = Type.small)
    }
}

@Composable
fun TitlePage(m: DuckModel, kind: Kind, id: Long) {
    val p = LocalPalette.current
    val api = m.api(kind)
    val read = load(kind, id) { api?.title(id) }
    val episodes = load(kind, id, "episodes") { if (kind == Kind.Sonarr) api?.episodes(id) else emptyList() }
    val more = load(read.value?.tmdbId, m.tmdb) { read.value?.tmdbId?.takeIf { it > 0 }?.let { m.tmdb?.detail(kind, it) } }.value
    var openSeason by rememberSaveable { mutableStateOf<Int?>(null) }
    var openEpisode by remember { mutableStateOf<Episode?>(null) }
    val t = read.value
    LaunchedEffect(t) { if (t != null) m.noted(kind, t) }
    var menu by remember { mutableStateOf("") }
    PageTop(m, "", kind) { if (t != null) Square(Icons.more, "More", plain = true) { menu = "menu" } }
    if (t == null) { Waiting(read, "Reading the ${kind.one}"); return }
    fun change(done: String, undo: (() -> Unit)? = null, block: suspend Api.() -> Unit) = m.act(kind, done, undo, after = { read.again(); episodes.again() }, block = block)
    fun monitor(on: Boolean) { change(if (on) "Monitoring ${t.title}" else "No longer monitoring ${t.title}", { m.act(kind, null, after = { read.again() }) { monitor(id, !on) } }) { monitor(id, on) } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp, 0.dp, 20.dp, 28.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(m, Place.OfTitle(kind, id), kind.tile, 104.dp, 156.dp)
                Column {
                    Text(t.title, color = p.text, style = Type.heading)
                    Text(listOf(if (t.year > 0) "${t.year}" else "", t.network.ifEmpty { t.studio }, if (t.runtime > 0) "${t.runtime} min" else "").filter { it.isNotEmpty() }.joinToString(", "), Modifier.padding(top = 4.dp), p.text2, style = Type.body)
                    Text(t.says(kind), Modifier.padding(top = 8.dp), if (t.wanting(kind)) p.badText else p.text, style = Type.title)
                    val file = listOf(t.movieFile?.quality?.quality?.name.orEmpty(), t.statistics.sizeOnDisk.let { if (it > 0) size(it) else "" }).filter { it.isNotEmpty() }
                    if (file.isNotEmpty()) Text(file.joinToString(", "), color = p.text2, style = Type.small)
                }
            }
            Row(Modifier.padding(top = 16.dp), Arrangement.spacedBy(8.dp)) {
                Pill(if (kind == Kind.Sonarr) "Search for missing" else "Search", Modifier.weight(1f), main = true, enabled = !m.busy) { change("${kind.label} is searching") { searchTitle(id) } }
                if (kind == Kind.Radarr) Pill("Pick a release", Modifier.weight(1f)) { m.open(Place.Releases(Hunt(kind, t.title, "movieId=$id"))) }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Monitored", Modifier.weight(1f), p.text, style = Type.title)
                Switch(t.monitored, { monitor(it) }, enabled = !m.busy)
            }
            if (t.overview.isNotEmpty()) Text(t.overview, Modifier.padding(top = 8.dp), p.text2, style = Type.body)
        }
        t.seasons.sortedByDescending { it.seasonNumber }.forEach { s ->
            item("s${s.seasonNumber}") {
                val open = openSeason == s.seasonNumber
                Column(Modifier.padding(top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(p.low)) {
                    Row(Modifier.fillMaxWidth().clickable(onClickLabel = if (open) "Close" else "Show episodes", role = Role.Button) { openSeason = if (open) null else s.seasonNumber }.padding(16.dp, 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(if (s.seasonNumber == 0) "Specials" else "Season ${s.seasonNumber}", color = p.text, style = Type.title)
                            Text(if (s.monitored) "Monitored" else "Not monitored", color = p.text2, style = Type.small)
                        }
                        Text("${s.statistics.episodeFileCount} of ${if (s.monitored) s.statistics.episodeCount else s.statistics.totalEpisodeCount}", color = if (s.monitored && s.statistics.missing > 0) p.badText else p.text2, style = Type.small)
                    }
                    if (open) {
                        Column(Modifier.padding(horizontal = 10.dp)) {
                            SheetRow(Icons.search, "Search for this season") { change("Sonarr is searching") { searchSeason(id, s.seasonNumber) } }
                            SheetRow(Icons.list, "Pick a season release") { m.open(Place.Releases(Hunt(kind, "${t.title}, season ${s.seasonNumber}", "seriesId=$id&seasonNumber=${s.seasonNumber}"))) }
                            SheetRow(Icons.eye, if (s.monitored) "Stop monitoring" else "Monitor this season") { change(if (s.monitored) "Season no longer monitored" else "Season monitored") { monitorSeason(id, s.seasonNumber, !s.monitored) } }
                        }
                        val list = episodes.value
                        if (list == null) Waiting(episodes, "Reading the episodes")
                        else list.filter { it.seasonNumber == s.seasonNumber }.sortedByDescending { it.episodeNumber }.forEach { e ->
                            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { openEpisode = e }.heightIn(min = 52.dp).padding(16.dp, 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                                Text("${e.episodeNumber}", Modifier.widthIn(min = 24.dp), p.text2, style = Type.title)
                                Text(e.title.ifEmpty { "No title yet" }, Modifier.weight(1f), p.text, style = Type.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                val missing = !e.hasFile && e.aired && e.monitored
                                Text(if (e.hasFile) "On disk" else if (!e.aired) "Not out" else if (missing) "Missing" else "Not monitored", color = if (missing) p.badText else p.text2, style = Type.small)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
        if (more != null) item("more") { Box(Modifier.padding(top = 18.dp)) { More(m, kind, more) } }
    }
    val shut = { menu = "" }
    when (menu) {
        "menu" -> Sheet(shut) {
            SheetTitle(t.title)
            SheetRow(Icons.pen, "Edit") { menu = "edit" }
            SheetRow(Icons.activity, "History") { menu = "history" }
            SheetRow(Icons.retry, "Refresh and scan its folder") { shut(); change("${kind.label} is refreshing ${t.title}") { refreshTitle(id) } }
            t.movieFile?.takeIf { it.id > 0 }?.let { SheetRow(Icons.bin, "Delete its file", danger = true) { menu = "file" } }
            SheetRow(Icons.bin, "Delete ${kind.one}", danger = true) { menu = "delete" }
        }
        "edit" -> EditSheet(m, kind, t, shut) { read.again() }
        "history" -> EventsSheet(m, kind, t, shut)
        "file" -> Confirm("Delete the file of ${t.title}?", "It is deleted from disk. Radarr looks for it again while it is monitored.", "Delete file", shut) { change("Deleted the file") { deleteFile(t.movieFile!!.id) } }
        "delete" -> DeleteTitle(kind, t, shut) { files, never -> m.act(kind, "Deleted ${t.title}", after = { if (m.stack.lastOrNull() == Place.OfTitle(kind, id)) m.back(); m.readLibrary(kind, again = true) }) { deleteTitle(id, files, never) } }
    }
    var dropping by remember { mutableStateOf<Episode?>(null) }
    dropping?.let { e -> Confirm("Delete the file of ${e.code}?", "It is deleted from disk, with any other episode in the same file. Sonarr looks for it again while it is monitored.", "Delete file", { dropping = null }) { change("Deleted the file") { deleteFile(e.episodeFileId) } } }
    openEpisode?.let { e ->
        val close = { openEpisode = null }
        Sheet(close) {
            SheetTitle("${e.code}  ${e.title}")
            SheetRow(Icons.search, "Search") { close(); change("Sonarr is searching") { searchEpisode(e.id) } }
            SheetRow(Icons.list, "Pick a release") { close(); m.open(Place.Releases(Hunt(kind, "${t.title} ${e.code}", "episodeId=${e.id}"))) }
            SheetRow(Icons.eye, if (e.monitored) "Stop monitoring" else "Monitor") { close(); change(if (e.monitored) "Episode no longer monitored" else "Episode monitored") { monitorEpisodes(listOf(e.id), !e.monitored) } }
            if (e.hasFile && e.episodeFileId > 0) SheetRow(Icons.bin, "Delete its file", danger = true) { close(); dropping = e }
        }
    }
}

@Composable
fun ReleasesPage(m: DuckModel, hunt: Hunt) {
    val p = LocalPalette.current
    val read = load(hunt) { m.api(hunt.kind)?.releases(hunt) }
    var order by rememberSaveable { mutableStateOf(ReleaseOrder.Best) }
    var picked by remember { mutableStateOf<Release?>(null) }
    PageTop(m, hunt.label)
    val all = read.value
    if (all == null) { Waiting(read, "Asking every indexer. This can take a minute."); return }
    if (all.isEmpty()) { Empty("No releases found", "None of your indexers has this right now."); return }
    var words by rememberSaveable { mutableStateOf("") }
    var fit by rememberSaveable { mutableStateOf(false) }
    val torrents = all.any { it.protocol == "torrent" }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp), Arrangement.spacedBy(8.dp)) { ReleaseOrder.entries.filter { it != ReleaseOrder.Seeders || torrents }.forEach { o -> Chip(o.label, o == order) { order = o } } }
    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        OutlinedTextField(words, { words = it }, Modifier.weight(1f), placeholder = { Text(if (all.size == 1) "Filter 1 release" else "Filter ${all.size} releases") }, singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
        Toggle("Only good", fit) { fit = !fit }
    }
    val shown = remember(all, order, words, fit) { all.filter { (!fit || !it.rejected) && words.trim().split(' ').all { w -> it.title.contains(w, true) || it.indexer.contains(w, true) } }.inOrder(order) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        if (shown.isEmpty()) item { Empty("Nothing matches", "Change the filter to see the rest.") }
        itemsIndexed(shown) { n, r ->
            GroupedRow(n, shown.size) {
                Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { picked = r }.padding(16.dp, 12.dp), Arrangement.spacedBy(4.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(r.quality.quality.name.ifEmpty { "Unknown quality" }, Modifier.weight(1f), p.text, style = Type.title)
                        Text(size(r.size), color = p.text, style = Type.title)
                    }
                    Text(r.title, color = p.text2, style = Type.small.copy(fontFamily = Mono), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(r.facts(), color = p.text2, style = Type.small)
                    if (r.rejected) Text("${hunt.kind.label} would skip this", color = p.badText, style = Type.small)
                }
            }
        }
    }
    picked?.let { r ->
        val close = { picked = null }
        Sheet(close) {
            SheetTitle("Download this one?")
            Column(Modifier.padding(horizontal = 6.dp), Arrangement.spacedBy(8.dp)) {
                Text(r.title, color = p.text2, style = Type.small.copy(fontFamily = Mono))
                Text("${r.quality.quality.name}, ${size(r.size)}. ${r.facts()}", color = p.text, style = Type.body)
                r.rejections.forEach { Text(it, color = p.badText, style = Type.body) }
            }
            Pill(if (r.rejected) "Download anyway" else "Download", Modifier.fillMaxWidth().padding(top = 16.dp), main = true, enabled = !m.busy) { close(); m.act(hunt.kind, "Sent to the downloader") { grab(r) } }
        }
    }
}

private fun Release.facts() = listOf(
    indexer, if (ageHours < 48) "${ageHours.toInt()} h old" else "${(ageHours / 24).toInt()} days old",
    if (protocol == "torrent") "torrent, ${seeders ?: 0} seeding" else "usenet", if (customFormatScore != 0) "score $customFormatScore" else "",
).filter { it.isNotEmpty() }.joinToString(", ")

@Composable
fun FindPage(m: DuckModel, start: Kind, first: String) {
    val p = LocalPalette.current
    var kind by rememberSaveable { mutableStateOf(start) }
    var words by rememberSaveable { mutableStateOf(first) }
    var asked by rememberSaveable { mutableStateOf(first) }
    var picked by remember { mutableStateOf<Found?>(null) }
    val read = load(kind, asked) { if (asked.isBlank()) emptyList() else m.api(kind)?.find(asked) }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    fun ask() { asked = words.trim(); keyboard?.hide() }
    PageTop(m, "Add a ${kind.one}", kind)
    Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        OutlinedTextField(words, { words = it }, Modifier.weight(1f), label = { Text("Name of the ${kind.one}") }, singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search), keyboardActions = KeyboardActions { ask() })
        Square(Icons.search, "Search", main = true) { ask() }
    }
    if (m.has(Kind.Sonarr) && m.has(Kind.Radarr)) Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp)) { listOf(Kind.Sonarr, Kind.Radarr).forEach { k -> Chip(k.many, k == kind) { kind = k } } }
    val found = read.value
    if (found == null) { Waiting(read, "Searching"); return }
    if (found.isEmpty()) { if (asked.isNotEmpty()) Empty("Nothing found", "Check the spelling, or try fewer words."); return }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        itemsIndexed(found) { n, f ->
            val t = f.title
            GroupedRow(n, found.size) {
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { if (t.id > 0) m.open(Place.OfTitle(kind, t.id)) else picked = f }.padding(14.dp, 12.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
                    if (t.remotePoster.startsWith("https://")) Poster(t.remotePoster, null, t.remotePoster, kind.tile, Modifier.size(58.dp, 84.dp)) else Tile(kind.tile, 58.dp, 84.dp)
                    Column(Modifier.weight(1f)) {
                        Text(t.title, color = p.text, style = Type.title)
                        Text(listOf(if (t.year > 0) "${t.year}" else "", t.network.ifEmpty { t.studio }).filter { it.isNotEmpty() }.joinToString(", "), color = p.text2, style = Type.small)
                        Text(t.overview, color = p.text2, style = Type.small, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (t.id > 0) Text("In library", color = p.text2, style = Type.small)
                }
            }
        }
    }
    picked?.let { f -> AddTitle(m, kind, f, { picked = null }) { picked = null; read.again() } }
}

@Composable
fun AddTitle(m: DuckModel, kind: Kind, f: Found, close: () -> Unit, added: () -> Unit) {
    val p = LocalPalette.current
    val (oldProfile, oldFolder) = remember { m.remembered(kind) }
    val read = load(kind) { m.api(kind)?.let { Triple(it.profiles(), it.folders(), it.labels()) } }
    var profile by remember { mutableIntStateOf(oldProfile) }
    var folder by remember { mutableStateOf(oldFolder) }
    var search by remember { mutableStateOf(true) }
    var more by remember { mutableStateOf(Extras(kind.monitoring.first().first)) }
    var open by remember { mutableStateOf(false) }
    Sheet(close) {
        SheetTitle("Add ${f.title.title}")
        val got = read.value
        if (got == null) { Waiting(read, "Reading the choices"); return@Sheet }
        val (profiles, folders, labels) = got
        Text("Quality", Modifier.padding(start = 6.dp, top = 6.dp, bottom = 4.dp), p.text, style = Type.section)
        profiles.forEach { q -> Choice(q.name, q.id == profile) { profile = q.id } }
        Text("Folder", Modifier.padding(start = 6.dp, top = 14.dp, bottom = 4.dp), p.text, style = Type.section)
        folders.filter { it.accessible }.forEach { d -> Choice(d.path, d.path == folder, "${size(d.freeSpace)} free") { folder = d.path } }
        Column(Modifier.padding(horizontal = 6.dp)) { Tick("Search for it now", search) { search = it } }
        if (!open) SheetRow(Icons.more, "More choices") { open = true }
        else {
            Picks("Monitor", kind.monitoring, more.monitor) { more = more.copy(monitor = it) }
            if (kind == Kind.Sonarr) Picks("Numbering", SERIES_TYPES, more.type) { more = more.copy(type = it) } else Picks("Look for it once it is", AVAILABLE, more.available) { more = more.copy(available = it) }
            if (labels.isNotEmpty()) {
                Text("Tags", Modifier.padding(start = 6.dp, top = 14.dp, bottom = 8.dp), p.text, style = Type.section)
                Flow { labels.forEach { l -> Toggle(l.label, l.id in more.tags) { more = more.copy(tags = if (l.id in more.tags) more.tags - l.id else more.tags + l.id) } } }
            }
            if (kind == Kind.Sonarr) Column(Modifier.padding(horizontal = 6.dp)) { Tick("A folder for each season", more.seasonFolder) { more = more.copy(seasonFolder = it) } }
        }
        val ready = profiles.any { it.id == profile } && folders.any { it.path == folder }
        Pill(if (ready) "Add" else "Choose a quality and a folder", Modifier.fillMaxWidth().padding(top = 12.dp), main = true, enabled = ready && !m.busy) {
            m.remember(kind, profile, folder)
            close()
            m.act(kind, "Added ${f.title.title}", after = { added(); m.readLibrary(kind, again = true) }) { addTitle(f, profile, folder, search, more) }
        }
    }
}
