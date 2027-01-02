package io.github.nomadcxx.duck

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

val Kind.many get() = if (this == Kind.Sonarr) "Shows" else "Movies"
val Kind.other get() = if (this == Kind.Sonarr) Kind.Radarr else Kind.Sonarr
val Kind.one get() = if (this == Kind.Sonarr) "show" else "movie"
/** Picks the right stand-in picture. */
val Kind.tile get() = if (this == Kind.Sonarr) "tv" else "movies"
const val COMING = "Coming up"

@Composable
fun Library(m: DuckModel, page: Place.Library, kinds: List<Kind>, connect: (Kind) -> Unit, show: (Over) -> Unit) {
    val p = LocalPalette.current
    if (kinds.isEmpty()) {
        PageTop(m, "Library")
        Empty("No library connected", "Connect Sonarr for shows or Radarr for movies.")
        Row(Modifier.padding(horizontal = 32.dp), Arrangement.spacedBy(8.dp)) { listOf(Kind.Sonarr, Kind.Radarr).forEach { k -> Pill(k.label, Modifier.weight(1f), main = true) { connect(k) } } }
        return
    }
    val pages = listOf(COMING, "On the way", "Wanted", "History") + if (Kind.Radarr in kinds) listOf("Collections") else emptyList()
    val tabs = kinds.map { it.many } + pages
    val tab = page.section.takeIf { it in tabs } ?: tabs.first()
    val kind = kinds.find { it.many == tab }
    // Back shares the row, so the covers start as high as they can.
    Row(Modifier.padding(start = 4.dp, top = 4.dp).semantics { paneTitle = "Library" }, verticalAlignment = Alignment.CenterVertically) {
        Square(Icons.back, "Back", plain = true, size = 40.dp) { m.back() }
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).selectableGroup().padding(start = 4.dp, end = 16.dp), Arrangement.spacedBy(8.dp)) {
            tabs.forEach { t -> Chip(t, t == tab, slim = true) { page.section = t } }
        }
    }
    if (kind == null) { when (tab) { "Wanted" -> Wanted(m, kinds); "On the way" -> Arriving(m, kinds, show); "History" -> LibraryHistory(m, kinds); "Collections" -> Collections(m); else -> Coming(m, kinds) }; return }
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
                }
                Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup(), Arrangement.spacedBy(8.dp)) { (listOf("All", "Missing", "Complete") + (if (kind == Kind.Sonarr) listOf("Running", "Ended") else emptyList()) + "Not monitored").forEach { f -> Chip(f, f == filter, slim = true) { filter = f } } }
            }
        }
        items(shown, { it.id }) { t ->
            Column(Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { m.open(Place.OfTitle(kind, t.id)) }) {
                BoxWithConstraints { Cover(m, Place.OfTitle(kind, t.id), kind.tile, maxWidth, maxWidth * 1.5f) }
                Text(t.title, Modifier.padding(start = 3.dp, top = 6.dp), p.text, style = Type.tab, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(t.says(kind), Modifier.padding(start = 3.dp, bottom = 3.dp), if (t.wanting(kind)) p.badText else p.text2, style = Type.small, maxLines = 1)
            }
        }
        if (shown.isEmpty()) item("none", { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
            Empty(if (all.isEmpty()) "No ${kind.many.lowercase()} yet" else "Nothing matches", "Search ${kind.label} to add a ${kind.one}.")
            Box(Modifier.fillMaxWidth(), Alignment.Center) { Pill("Search ${kind.label}", main = true) { m.open(Place.Find(kind, words.trim())) } }
        }
    } }
    if (sorting) Sheet({ sorting = false }) {
        SheetTitle("Sort by")
        TitleOrder.entries.filter { it != TitleOrder.Next || kind == Kind.Sonarr }.forEach { o -> Choice(o.label, o == order) { order = o; sorting = false } }
        SheetRow(Icons.retry, "Check the feeds for new releases") { sorting = false; m.act(kind, "${kind.label} is checking its feeds") { rss() } }
    }
}

@Composable
fun CalendarMark(kind: Kind) {
    val p = LocalPalette.current
    val tv = kind == Kind.Sonarr
    Box(Modifier.size(8.dp).clip(RoundedCornerShape(if (tv) 8.dp else 1.dp)).background(if (tv) p.download else p.unpack))
}

@Composable
private fun Coming(m: DuckModel, available: List<Kind>) {
    val p = LocalPalette.current
    val month = m.layout.month
    var only by rememberSaveable { mutableStateOf<Kind?>(null) }
    val kinds = available.filter { only == null || it == only }.ifEmpty { available }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Row(Modifier.selectableGroup(), Arrangement.spacedBy(8.dp)) {
            Chip("List", !month) { m.arrange(m.layout.copy(month = false)) }
            Chip("Month", month) { m.arrange(m.layout.copy(month = true)) }
        }
        VerticalDivider(Modifier.height(24.dp))
        if (available.size == 1) Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) { CalendarMark(available[0]); Text(available[0].many, color = p.text2, style = Type.small) } else available.forEach { k ->
            FilterChip(only == k, { only = if (only == k) null else k }, { Text(k.many, style = Type.label) },
                leadingIcon = { CalendarMark(k) }, modifier = Modifier.heightIn(min = 48.dp))
        }
    }
    if (month) { Month(m, kinds); return }
    val today = LocalDate.now()
    val read = load(kinds, today) {
        val apis = kinds.mapNotNull { m.api(it) }
        val (items, problems) = comingIsolated(apis, today.minusDays(7), today.plusDays(28))
        if (items.isEmpty() && apis.isNotEmpty() && problems.size == apis.size) throw Unreachable(problems.first())
        items.groupBy { it.day } to problems
    }
    val result = read.value
    if (result == null) { Waiting(read, "Reading the calendar"); return }
    val (days, warnings) = result
    if (days.isEmpty() && warnings.isEmpty()) { Empty("Nothing coming up", "No releases in this view for the next four weeks."); return }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        warnings.forEachIndexed { idx, w ->
            item("warn:$idx") {
                Warn(w)
            }
        }
        if (days.isEmpty()) item("empty") { Empty("Nothing coming up", "No releases in this view for the next four weeks.") }
        days.forEach { (d, list) ->
            item("d$d") { Section(if (d == today.plusDays(1)) "Tomorrow" else day(d.atTime(12, 0).atZone(ZoneId.systemDefault()).toEpochSecond()), count(list.size)) }
            itemsIndexed(list, { idx, x -> "${x.place.kind}:${x.place.id}:${x.day}:$idx" }) { n, x ->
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
        CalendarMark(x.place.kind)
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
    PageTop(m, kind.label, kind) { if (t != null) Square(Icons.more, "More", plain = true) { menu = "menu" } }
    if (t == null) { Waiting(read, "Reading the ${kind.one}"); return }
    fun change(done: String, undo: (() -> Unit)? = null, block: suspend Api.() -> Unit) = m.act(kind, done, undo, after = { read.again(); episodes.again() }, block = block)
    fun monitor(on: Boolean) { change(if (on) "Monitoring ${t.title}" else "No longer monitoring ${t.title}", { m.act(kind, null, after = { read.again() }) { monitor(id, !on) } }) { monitor(id, on) } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp, 0.dp, 20.dp, 28.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(m, Place.OfTitle(kind, id), kind.tile, 104.dp, 156.dp)
                Column {
                    Text(t.title, Modifier.semantics { heading() }, p.text, style = Type.heading)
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
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(14.dp))
                    .toggleable(value = t.monitored, enabled = !m.busy, role = Role.Switch) { monitor(it) }
                    .heightIn(min = 48.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Monitored", Modifier.weight(1f), p.text, style = Type.title)
                Switch(t.monitored, onCheckedChange = null, enabled = !m.busy)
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
    val read = load(hunt, slow = true) { m.api(hunt.kind)?.releases(hunt) }
    var order by rememberSaveable { mutableStateOf(ReleaseOrder.Best) }
    var picked by remember { mutableStateOf<Release?>(null) }
    PageTop(m, hunt.label)
    val all = read.value
    if (all == null) { Waiting(read, "Asking every indexer. This can take a minute."); return }
    if (all.isEmpty()) { Empty("No releases found", "None of your indexers has this right now."); return }
    var words by rememberSaveable { mutableStateOf("") }
    var fit by rememberSaveable { mutableStateOf(false) }
    val torrents = all.any { it.protocol == "torrent" }
    Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal = 16.dp, vertical = 6.dp), Arrangement.spacedBy(8.dp)) { ReleaseOrder.entries.filter { it != ReleaseOrder.Seeders || torrents }.forEach { o -> Chip(o.label, o == order, slim = true) { order = o } } }
    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        OutlinedTextField(words, { words = it }, Modifier.weight(1f), placeholder = { Text(if (all.size == 1) "Filter 1 release" else "Filter ${all.size} releases") }, singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
        Toggle("Only good", fit) { fit = !fit }
    }
    val shown = remember(all, order, words, fit) { all.filter { (!fit || !it.rejected) && words.trim().split(' ').all { w -> it.title.contains(w, true) || it.indexer.contains(w, true) } }.inOrder(order) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        if (shown.isEmpty()) item { Empty("Nothing matches", "Change the filter to see the rest.") }
        itemsIndexed(shown, { idx, r -> "${r.guid.ifEmpty { r.title }}:$idx" }) { n, r ->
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
fun FindPage(m: DuckModel, place: Place.Find) {
    val p = LocalPalette.current
    val kind = place.kind
    val asked = place.asked
    val read = load(kind, asked, slow = true) { if (asked.isEmpty()) emptyList() else m.api(kind)?.find(asked) }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    fun ask() {
        val query = place.words.trim()
        if (query == asked && read.problem != null) read.again()
        place.asked = query
        keyboard?.hide()
    }
    PageTop(m, "Add to ${kind.label}", kind)
    if (m.has(Kind.Sonarr) && m.has(Kind.Radarr)) {
        Row(Modifier.padding(16.dp, 6.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
            listOf(Kind.Sonarr, Kind.Radarr).forEach { k ->
                Chip(k.many, k == kind, Modifier.weight(1f)) { place.kind = k; ask() }
            }
        }
    }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    Row(Modifier.padding(16.dp, 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        OutlinedTextField(place.words, { place.words = it }, Modifier.weight(1f).focusRequester(focus),
            label = { Text(if (kind == Kind.Sonarr) "Show title or tvdb:ID" else "Movie title or tmdb:ID") },
            singleLine = true, shape = MaterialTheme.shapes.large,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions { ask() })
        Square(Icons.search, "Search", main = true) { ask() }
    }
    LaunchedEffect(Unit) { if (asked.isEmpty() && m.adding == null) focus.requestFocus() }
    if (asked.isEmpty()) return
    val found = read.value
    if (found == null) { Waiting(read, "Searching ${kind.label}"); return }
    if (found.isEmpty()) { Empty("Nothing found", "Check the spelling or try fewer words."); return }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 6.dp, bottom = 24.dp)) {
        itemsIndexed(found, { idx, f -> "${f.kind}:${f.title.externalId(f.kind)}:${f.title.title}:$idx" }) { n, f ->
            val t = f.title
            val owned = m.libraryId(f) != null
            GroupedRow(n, found.size) {
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (owned) "Open in library" else "Choose how to add") {
                    keyboard?.hide()
                    m.select(f)
                }.padding(14.dp, 12.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
                    LookupPoster(t, kind)
                    Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                        Text(t.title, color = p.text, style = Type.title)
                        Text(t.facts(), color = p.text2, style = Type.small)
                        if (owned) Text("In library", color = p.goodInk, style = Type.label)
                        else Text(t.overview, color = p.text2, style = Type.small, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(if (owned) Icons.check else Icons.plus, null, tint = if (owned) p.goodInk else p.orangeInk)
                }
            }
        }
    }
}

private fun Title.facts() = listOf(if (year > 0) "$year" else "", network.ifEmpty { studio }, if (runtime > 0) "$runtime min" else "")
    .filter { it.isNotEmpty() }.joinToString(" · ")

@Composable
private fun LookupPoster(t: Title, kind: Kind) {
    val url = t.remotePoster.replace("/t/p/original/", "/t/p/w342/")
    if (url.startsWith("https://")) Poster(url, null, url, kind.tile, Modifier.size(60.dp, 90.dp))
    else Tile(kind.tile, 60.dp, 90.dp)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddTitle(m: DuckModel, f: Found) {
    val p = LocalPalette.current
    val kind = f.kind
    val read = load(kind) {
        m.api(kind)?.let { api ->
            coroutineScope {
                val profiles = async { api.profiles().filter { it.id > 0 } }
                val folders = async { api.folders().filter { it.accessible && it.path.isNotBlank() } }
                val tags = api.labels()
                Triple(profiles.await(), folders.await(), tags)
            }
        }
    }
    ModalBottomSheet({ m.select(null) }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        val choices = read.value
        if (choices == null) { Waiting(read, "Reading ${kind.label} settings"); return@ModalBottomSheet }
        val (profiles, folders, labels) = choices
        val (oldProfile, oldFolder) = remember { m.remembered(kind) }
        var profile by rememberSaveable { mutableIntStateOf(if (oldProfile > 0) oldProfile else profiles.singleOrNull()?.id ?: 0) }
        var folder by rememberSaveable { mutableStateOf(oldFolder.ifEmpty { folders.singleOrNull()?.path.orEmpty() }) }
        var search by rememberSaveable { mutableStateOf(true) }
        var monitor by rememberSaveable { mutableStateOf(kind.monitoring.first().first) }
        var type by rememberSaveable { mutableStateOf(f.title.seriesType.takeIf { t -> SERIES_TYPES.any { it.first == t } } ?: "standard") }
        var seasonFolder by rememberSaveable { mutableStateOf(true) }
        var available by rememberSaveable { mutableStateOf("released") }
        var tags by rememberSaveable { mutableStateOf(listOf<Int>()) }
        var advanced by rememberSaveable { mutableStateOf(false) }
        val missing = when {
            profiles.isEmpty() -> "Create a quality profile in ${kind.label}, then try again."
            folders.isEmpty() -> "No accessible root folder. Check folders and permissions in ${kind.label}."
            else -> null
        }
        val owned = m.libraryId(f)
        val ready = profiles.any { it.id == profile } && folders.any { it.path == folder }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
            Row(Modifier.padding(horizontal = 6.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                val preview = (m.stack.lastOrNull() as? Place.Preview)?.pick
                if (preview != null && preview.poster.isNotEmpty()) {
                    Poster(preview.poster, null, preview.poster, kind.tile, Modifier.size(60.dp, 90.dp))
                } else LookupPoster(f.title, kind)
                Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                    Text(f.title.title, Modifier.semantics { heading() }, p.text, style = Type.heading)
                    Text(f.title.facts(), color = p.text2, style = Type.small)
                }
                Mark(kind, 36.dp)
            }
            if (owned != null) Text("Already in your library", Modifier.padding(12.dp), p.goodInk, style = Type.title)
            else if (missing != null) Waiting(Loaded(null, missing, read.again), "")
            else if (!m.submitting) {
                Picks("Quality profile", profiles.map { "${it.id}" to it.name }, "$profile") { profile = it.toInt() }
                Text("Root folder", Modifier.padding(start = 6.dp, top = 16.dp), p.text, style = Type.section)
                folders.forEach { d -> Choice(d.path, d.path == folder, "${size(d.freeSpace)} free") { folder = d.path } }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                if (advanced) {
                    Picks("Monitor", kind.monitoring, monitor) { monitor = it }
                    if (kind == Kind.Sonarr) {
                        Picks("Numbering", SERIES_TYPES, type) { type = it }
                        Tick("A folder for each season", seasonFolder) { seasonFolder = it }
                    } else Picks("Minimum availability", AVAILABLE, available) { available = it }
                    if (labels.isNotEmpty()) {
                        Text("Tags", Modifier.padding(start = 6.dp, top = 14.dp, bottom = 8.dp), p.text, style = Type.section)
                        Flow { labels.forEach { l -> Toggle(l.label, l.id in tags) { tags = if (l.id in tags) tags - l.id else tags + l.id } } }
                    }
                    SheetRow(Icons.tune, "Fewer options") { advanced = false }
                } else {
                    SheetRow(Icons.eye, "Monitor", kind.monitoring.first { it.first == monitor }.second) { advanced = true }
                    val setting = if (kind == Kind.Sonarr) SERIES_TYPES.first { it.first == type } else AVAILABLE.first { it.first == available }
                    SheetRow(Icons.tune, "More options", setting.second + if (tags.isEmpty()) "" else " · ${tags.size} selected") { advanced = true }
                }
                Tick(if (kind == Kind.Sonarr) "Search for missing episodes now" else "Search for this movie now", search) { search = it }
            }
        }
        Column(Modifier.padding(18.dp, 12.dp, 18.dp, 20.dp), Arrangement.spacedBy(10.dp)) {
            m.addProblem?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, p.badInk, style = Type.body) }
            if (owned != null) Pill("Open in library", Modifier.fillMaxWidth(), main = true) { m.select(null); m.open(Place.OfTitle(kind, owned)) }
            else if (missing == null) {
                val label = when {
                    m.submitting -> "Adding to ${kind.label}…"
                    profiles.none { it.id == profile } -> "Choose a quality profile"
                    !ready -> "Choose a root folder"
                    else -> "Add to ${kind.label}"
                }
                Pill(label, Modifier.fillMaxWidth(), main = true, enabled = ready && !m.submitting) {
                    m.add(f, profile, folder, search, Extras(monitor, type, seasonFolder, available, tags.intersect(labels.map { it.id }.toSet())))
                }
            }
        }
    }
}
