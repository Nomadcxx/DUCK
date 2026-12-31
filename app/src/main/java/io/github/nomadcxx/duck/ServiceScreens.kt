package io.github.nomadcxx.duck

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant

@Composable
fun Services(m: DuckModel, onEdit: (Kind) -> Unit, show: (Over) -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp, 8.dp), Arrangement.spacedBy(10.dp)) {
        Kind.entries.forEach { k ->
            val link = m.links[k]
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(p.low).padding(18.dp), Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Lockup(k, Modifier.weight(1f), 40.dp)
                    if (link == null) Pill("Connect", main = true) { onEdit(k) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (link != null) Box(Modifier.size(10.dp).clip(CircleShape).background(if (link.route != null) p.library else if (link.problem != null) p.bad else p.text2))
                    Text(
                            link?.let { it.problem ?: it.route?.let { r -> "Connected, using the ${r.name.lowercase()} address" } ?: "Looking for it" } ?: when (k) {
                                Kind.NZBduck -> "Usenet downloads"
                                Kind.Sonarr -> "Shows"
                                Kind.Radarr -> "Movies"
                                Kind.QBittorrent -> "Torrents"
                                Kind.Plex2Jellyfin -> "Sorts finished files into your library"
                            },
                        color = if (link?.problem != null) p.badText else p.text2, style = Type.small,
                    )
                }
                m.arr[k]?.health?.filter { it.type != "ok" }?.take(3)?.forEach { Text(it.message, color = p.text2, style = Type.small) }
                if (link != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (k == Kind.QBittorrent) Pill("Torrents", Modifier.weight(1f)) { m.open(Place.Torrents) }
                    if (k == Kind.Plex2Jellyfin) Pill("Open", Modifier.weight(1f)) { m.open(Place.Plex) }
                    Pill("Change", Modifier.weight(1f)) { onEdit(k) }
                    Pill("Disconnect") { show(Over.Forget(k)) }
                }
            }
        }
        TmdbCard(m)
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(p.low).padding(12.dp, 4.dp, 12.dp, 18.dp)) {
            Picks("Theme", listOf("system" to "Like the phone", "dark" to "Dark", "light" to "Light"), m.theme) { m.useTheme(it) }
            Picks("Open DUCK on", listOf("Home", "Now", "Library").map { it to it }, m.firstTab) { m.startOn(it) }
            Spacer(Modifier.height(10.dp))
            SheetRow(Icons.home, "Rows on Home") { show(Over.HomeRows) }
            WidgetRow(m)
            LockRow(m)
            BackupRows(m)
        }
    }
}

/** Asks for a fingerprint, a face or the phone's own lock. */
fun unlock(context: android.content.Context, why: String, done: () -> Unit) {
    val at = android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK or android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
    android.hardware.biometrics.BiometricPrompt.Builder(context).setTitle(why).setAllowedAuthenticators(at).build()
        .authenticate(android.os.CancellationSignal(), context.mainExecutor, object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult) = done()
        })
}

@Composable
private fun WidgetRow(m: DuckModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    SheetRow(Icons.now, "Add the widget to the home screen") {
        val manager = android.appwidget.AppWidgetManager.getInstance(context)
        if (!manager.requestPinAppWidget(android.content.ComponentName(context, Widget::class.java), null, null)) m.notice = Notice("Hold the home screen and choose Widgets to add it.")
    }
}

@Composable
private fun LockRow(m: DuckModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // Both ways need proof, or anyone holding the phone could switch it off.
    SheetRow(Icons.lock, "Lock DUCK", if (m.lock) "On" else "Off") {
        if (!context.getSystemService(android.app.KeyguardManager::class.java).isDeviceSecure) if (m.lock) m.useLock(false) else m.notice = Notice("Set a screen lock on the phone first.")
        else unlock(context, if (m.lock) "Stop locking DUCK" else "Lock DUCK") { m.useLock(!m.lock) }
    }
}

@Composable
private fun BackupRows(m: DuckModel) {
    // Not saveable: a password must not be written into Android's saved screen state.
    var saving by remember { mutableStateOf<String?>(null) }
    var asking by remember { mutableStateOf(false) }
    var from by remember { mutableStateOf<android.net.Uri?>(null) }
    val save = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")) { to -> val w = saving; saving = null; if (to != null) if (w != null) m.backup(to, w) else m.notice = Notice("DUCK was closed in between. Try again.") }
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { from = it }
    SheetRow(Icons.box, "Save a backup") { asking = true }
    SheetRow(Icons.retry, "Restore a backup") { pick.launch(arrayOf("*/*")) }
    if (asking) Ask("Password for the backup", "At least 8 characters", "Choose where", "", secret = true, hidden = true, close = { asking = false }) {
        if (it.length < 8) m.notice = Notice("The backup holds every key and login, so its password needs at least 8 characters.") else { saving = it; save.launch("DUCK-${java.time.LocalDate.now()}.duckbackup") }
    }
    from?.let { uri -> Ask("Password of the backup", "Password", "Restore", "", secret = true, hidden = true, close = { from = null }) { m.restore(uri, it) } }
}

@Composable
private fun TmdbCard(m: DuckModel) {
    val p = LocalPalette.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(p.low).padding(18.dp), Arrangement.spacedBy(10.dp)) {
        androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.word_tmdb), "TMDB", Modifier.height(18.dp))
        Text(if (m.tmdb != null) "Supplies the lists on Home, with cast and streaming services." else "A free TMDB key adds more lists to Home, with genres, streaming services, cast and similar titles. Without one, Home uses Radarr and TVmaze.", color = p.text2, style = Type.small)
        Text("This product uses the TMDB API but is not endorsed or certified by TMDB.", color = p.text2, style = Type.small)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(if (m.tmdb != null) "Change key" else "Enter key", Modifier.weight(1f), main = m.tmdb == null) { asking = true }
            if (m.tmdb != null) Pill("Remove") { scope.launch { m.useTmdb(null) } }
            else Pill("Get a key") { try { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://www.themoviedb.org/settings/api"))) } catch (_: android.content.ActivityNotFoundException) { m.notice = Notice("There is no browser to open it.") } }
        }
    }
    if (asking) Ask("TMDB key", "API key or read access token", "Save", "", secret = true, close = { asking = false }) { k -> scope.launch { m.notice = Notice(m.useTmdb(k) ?: "Home now uses TMDB") } }
}

val Torrent.title get() = ReleaseName.parse(name).title

@Composable
fun TorrentRow(m: DuckModel, t: Torrent, hold: (() -> Unit)? = null, open: () -> Unit) = ItemRow(
    t.name, t.category, t.track(), if (t.category.isEmpty()) t.says() else "${t.says()}, ${t.category}",
    if (t.dlspeed > 0 && t.eta in 1 until 8_640_000) "${duration(t.eta)} left" else size(t.size),
    bad = t.broken, art = { Cover(m, m.ownerOf(t.hash), t.category) }, onHold = hold, onOpen = open,
)

@Composable
fun TorrentSheet(m: DuckModel, hash: String, close: () -> Unit, show: (Over) -> Unit) {
    val p = LocalPalette.current
    // The short list holds only unfinished ones, so read this one by itself.
    val read = load(hash, m.torrents.find { it.hash == hash }) { m.api(Kind.QBittorrent)?.get<List<Torrent>>("torrents/info?hashes=$hash")?.firstOrNull() ?: throw Unreachable("That torrent is no longer in qBittorrent.") }
    var last by remember { mutableStateOf<Torrent?>(null) }
    LaunchedEffect(read.value) { read.value?.let { last = it } }
    Sheet(close) {
        val t = read.value ?: last
        if (t == null) { Waiting(read, "Reading the torrent"); return@Sheet }
        val context = androidx.compose.ui.platform.LocalContext.current
        SheetTitle(t.title)
        Text("${t.says()}. ${size(t.size)}, ${t.seeds} seeding, ratio ${"%.2f".format(t.ratio)}.", Modifier.padding(start = 6.dp, end = 6.dp, bottom = 8.dp), p.text2, style = Type.body)
        fun run(done: String?, block: suspend Api.() -> Unit) { close(); m.act(Kind.QBittorrent, done, block = block) }
        if (t.stopped || t.broken) SheetRow(Icons.play, if (t.broken) "Try again" else "Resume") { run(if (t.broken) "Trying ${t.title} again" else null) { torrent("start", t) } } else SheetRow(Icons.pause, "Pause") { run("Paused ${t.title}") { torrent("stop", t) } }
        if (!t.done) SheetRow(Icons.top, "Move to top") { run("Moved ${t.title} to the top") { torrent("topPrio", t) } }
        SheetRow(Icons.tag, "Category", t.category.ifEmpty { "None" }) { show(Over.TorrentCategory(t)) }
        SheetRow(Icons.flag, "Tags", t.tagged.joinToString().ifEmpty { "None" }) { show(Over.TorrentTags(t)) }
        SheetRow(Icons.list, "Files, trackers and peers") { close(); m.open(Place.OfTorrent(hash)) }
        if (!t.done) SheetRow(Icons.play, if (t.forced) "Stop forcing it" else "Force start") { run(if (t.forced) "${t.title} waits its turn again" else "Forced ${t.title}") { torrent("setForceStart", t, "value" to "${!t.forced}") } }
        SheetRow(Icons.tune, "Speed limits", if (t.limit > 0) "${size(t.limit)}/s" else if (t.upLimit > 0) "Upload only" else "None") { show(Over.TorrentLimit(t)) }
        if (!t.done) SheetRow(Icons.list, if (t.inOrder) "Download in any order" else "Download in order") { run(if (t.inOrder) "${t.title} downloads in any order" else "${t.title} downloads from start to end") { torrent("toggleSequentialDownload", t) } }
        SheetRow(Icons.pen, "Rename") { show(Over.RenameTorrent(t)) }
        if (t.magnet.isNotEmpty()) SheetRow(Icons.copy, "Copy the magnet link") { copy(context, "Magnet link", t.magnet); close(); m.notice = Notice("Copied") }
        SheetRow(Icons.check, "Check the files again") { run("Checking ${t.title}") { torrent("recheck", t) } }
        SheetRow(Icons.bin, "Delete torrent", danger = true) { show(Over.DeleteTorrent(t)) }
    }
}

/** The categories a downloader has, with room to make a new one where it allows that. An empty one means [none]. */
@Composable
fun Categories(all: List<String>, on: String, none: String, canMake: Boolean, pick: (String) -> Unit) {
    var asking by remember { mutableStateOf(false) }
    val shown = (all + on).filter { it.isNotEmpty() }.distinct()
    Picks("Category", listOf("" to none) + shown.map { it to it }, on, pick)
    if (canMake) SheetRow(Icons.plus, "New category") { asking = true }
    // A slash makes one category sit under another, which qBittorrent allows.
    if (asking) Ask("New category", "Name", "Use it", "", close = { asking = false }) { it.trim().let { c -> if (c.isNotEmpty()) pick(c) } }
}

@Composable
fun Tags(all: List<String>, on: Set<String>, change: (Set<String>) -> Unit) {
    var asking by remember { mutableStateOf(false) }
    Text("Tags", Modifier.padding(start = 6.dp, top = 14.dp, bottom = 4.dp), LocalPalette.current.text, style = Type.section)
    Flow { (all + on).distinct().forEach { t -> Toggle(t, t in on) { change(if (t in on) on - t else on + t) } } }
    SheetRow(Icons.plus, "New tag") { asking = true }
    if (asking) Ask("New tag", "Name", "Use it", "", close = { asking = false }) { it.split(',').map { t -> t.trim() }.filter { t -> t.isNotEmpty() }.let { new -> change(on + new) } }
}

@Composable
fun TorrentCategory(m: DuckModel, t: Torrent, close: () -> Unit) {
    val p = LocalPalette.current
    val read = load(t.hash) { m.api(Kind.QBittorrent)?.torrentCategories() }
    var on by remember { mutableStateOf(t.category) }
    Sheet(close) {
        SheetTitle(t.title)
        val all = read.value
        if (all == null) { Waiting(read, "Reading the categories"); return@Sheet }
        if (m.ownerOf(t.hash) != null) Text("Sonarr and Radarr find their downloads by category. This one is theirs, so moving it can stop the import.", Modifier.padding(horizontal = 6.dp), p.badText, style = Type.small)
        Categories(all, on, "None", canMake = true) { on = it }
        Pill("Save", Modifier.fillMaxWidth().padding(top = 12.dp), main = true, enabled = on != t.category) { close(); m.categorise(t, on, on.isNotEmpty() && on !in all) }
    }
}

@Composable
fun TorrentTags(m: DuckModel, t: Torrent, close: () -> Unit) {
    val read = load(t.hash) { m.api(Kind.QBittorrent)?.torrentTags() }
    var on by remember { mutableStateOf(t.tagged) }
    Sheet(close) {
        SheetTitle(t.title)
        val all = read.value
        if (all == null) { Waiting(read, "Reading the tags"); return@Sheet }
        Tags(all, on) { on = it }
        Pill("Save", Modifier.fillMaxWidth().padding(top = 12.dp), main = true, enabled = on != t.tagged) { close(); m.tag(t, on) }
    }
}

@Composable
private fun AskWithTick(title: String, text: String, tick: String, action: (Boolean) -> String, close: () -> Unit, go: (Boolean) -> Unit) {
    val p = LocalPalette.current
    var on by remember { mutableStateOf(false) }
    AlertDialog(
        close, { TextButton({ close(); go(on) }) { Text(action(on), color = p.badInk) } }, dismissButton = { TextButton(close) { Text("Cancel", color = p.text) } },
        title = { Text(title) }, text = { Column { Text(text); Tick(tick, on) { on = it } } },
    )
}

@Composable
fun DeleteTorrent(t: Torrent, close: () -> Unit, go: (Boolean) -> Unit) =
    AskWithTick("Delete ${t.title}?", "It leaves qBittorrent. The downloaded files stay unless you choose to delete them.", "Delete the files too", { if (it) "Delete with files" else "Delete" }, close, go)

@Composable
fun DropStuck(kind: Kind, i: ArrQueueItem, close: () -> Unit, go: (Boolean) -> Unit) =
    AskWithTick("Remove ${ReleaseName.parse(i.title).title}?", "The download is deleted from the downloader too, with its files.", "Never pick this release again", { "Remove" }, close, go)

@Composable
fun TorrentsPage(m: DuckModel, show: (Over) -> Unit) {
    // The whole list can be long, so it is read less often than the moving ones on Now.
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(10_000); tick++ } }
    val read = load(m.links[Kind.QBittorrent]?.connection, tick, m.changes) { m.api(Kind.QBittorrent)?.torrents() }
    var last by remember { mutableStateOf<List<Torrent>?>(null) }
    LaunchedEffect(read.value) { read.value?.let { last = it } }
    var filter by rememberSaveable { mutableStateOf("All") }
    PageTop(m, "Torrents", Kind.QBittorrent) { Square(Icons.plus, "Add a torrent", main = true) { m.incoming = Incoming(torrent = true) } }
    val all = read.value ?: last
    if (all == null) { Waiting(read, "Reading your torrents"); return }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(16.dp, 6.dp), Arrangement.spacedBy(8.dp)) { listOf("All", "Downloading", "Finished", "Broken").forEach { f -> Chip(f, f == filter) { filter = f } } }
    var group by rememberSaveable { mutableStateOf("") }
    val groups = remember(all) { (all.map { it.category }.filter { it.isNotEmpty() }.distinct().sorted() + all.flatMap { it.tagged }.distinct().sorted()).distinct() }
    if (groups.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(16.dp, 0.dp, 16.dp, 6.dp), Arrangement.spacedBy(8.dp)) { groups.forEach { g -> Toggle(g, g == group) { group = if (g == group) "" else g } } }
    var words by rememberSaveable { mutableStateOf("") }
    var order by rememberSaveable { mutableStateOf("Newest") }
    var sorting by remember { mutableStateOf(false) }
    // Holding a row starts picking several.
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var dropping by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(picked.isNotEmpty()) { picked = emptySet() }
    val chosen = all.filter { it.hash in picked }
    if (chosen.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(16.dp, 2.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        Text("${chosen.size} picked", Modifier.weight(1f), LocalPalette.current.text, style = Type.title)
        Square(Icons.play, "Resume them") { picked = emptySet(); m.act(Kind.QBittorrent, "Resumed ${count(chosen.size)}") { torrents("start", chosen) } }
        Square(Icons.pause, "Pause them") { picked = emptySet(); m.act(Kind.QBittorrent, "Paused ${count(chosen.size)}") { torrents("stop", chosen) } }
        Square(Icons.bin, "Delete them") { dropping = true }
        Square(Icons.cross, "Stop picking", plain = true) { picked = emptySet() }
    } else Row(Modifier.fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        OutlinedTextField(words, { words = it }, Modifier.weight(1f), placeholder = { Text(if (all.size == 1) "Filter 1 torrent" else "Filter ${all.size} torrents") }, singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
        Square(Icons.tune, "Sort") { sorting = true }
    }
    if (dropping) AskWithTick("Delete ${count(chosen.size)}?", "They leave qBittorrent. The downloaded files stay unless you choose to delete them.", "Delete the files too", { if (it) "Delete with files" else "Delete" }, { dropping = false }) { files -> picked = emptySet(); m.act(Kind.QBittorrent, "Deleted ${count(chosen.size)}") { torrents("delete", chosen, "deleteFiles" to "$files") } }
    if (sorting) Sheet({ sorting = false }) { SheetTitle("Sort by"); listOf("Newest", "Name", "Largest", "Progress", "Ratio", "Speed").forEach { o -> Choice(o, o == order) { order = o; sorting = false } } }
    val shown = all.filter { t -> words.trim().split(' ').all { t.name.contains(it, true) } }.filter { (group !in groups || it.category == group || group in it.tagged) && when (filter) { "Downloading" -> !it.done; "Finished" -> it.done; "Broken" -> it.broken; else -> true } }.let { l -> when (order) {
        "Name" -> l.sortedBy { it.name.lowercase() }; "Largest" -> l.sortedByDescending { it.size }; "Progress" -> l.sortedBy { it.progress }
        "Ratio" -> l.sortedByDescending { it.ratio }; "Speed" -> l.sortedByDescending { it.dlspeed + it.upspeed }; else -> l
    } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        itemsIndexed(shown, { _, t -> t.hash }) { n, t -> GroupedRow(n, shown.size) { Box(Modifier.background(if (t.hash in picked) LocalPalette.current.tint else androidx.compose.ui.graphics.Color.Transparent)) { TorrentRow(m, t, { picked = picked + t.hash }) { if (picked.isEmpty()) show(Over.OfTorrent(t.hash)) else picked = if (t.hash in picked) picked - t.hash else picked + t.hash } } } }
        if (shown.isEmpty()) item { Empty("No torrents here", "Tap + to add a magnet link or a torrent file.") }
    }
}

@Composable
fun PlexPage(m: DuckModel) {
    val p = LocalPalette.current
    val api = m.api(Kind.Plex2Jellyfin)
    val status = load(api) { api?.daemon() }
    val held = load(api, "held") { api?.heldFiles() }
    var words by rememberSaveable { mutableStateOf("") }
    var asked by rememberSaveable { mutableStateOf("") }
    val trace = load(api, asked) { if (asked.isBlank()) emptyList() else api?.trace(asked) }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    fun ask() { asked = words.trim(); keyboard?.hide() }
    var approving by remember { mutableStateOf<Task?>(null) }
    PageTop(m, "Plex2Jellyfin", Kind.Plex2Jellyfin)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            val s = status.value
            Column(Modifier.padding(20.dp, 6.dp)) {
                Text(if (s == null) status.problem ?: "Checking" else when (s.state) { "running" -> "Running"; "stopped" -> "Stopped"; "interrupted" -> "Running, with unfinished work"; else -> s.state }, color = if (s?.state == "running") p.goodInk else p.badText, style = Type.title)
                if (s != null && s.uptime > 0) Text("Version ${s.version}, up for ${duration(s.uptime)}", color = p.text2, style = Type.small)
            }
        }
        for ((title, state) in listOf("Needs your approval" to "flagged", "Failed" to "failed")) {
            val list = m.tasks.filter { it.status == state }
            if (list.isEmpty()) continue
            item(title) { Section(title, count(list.size)) }
            itemsIndexed(list, { _, t -> t.id }) { n, t ->
                GroupedRow(n, list.size) {
                    Column(Modifier.padding(16.dp, 12.dp), Arrangement.spacedBy(6.dp)) {
                        Text(t.what, color = p.text, style = Type.title)
                        t.about.forEach { Text(it, color = p.text2, style = Type.small) }
                        if (t.error.isNotEmpty()) Text(t.error, color = p.badText, style = Type.small)
                        Row(Modifier.padding(top = 4.dp), Arrangement.spacedBy(8.dp)) {
                            if (state == "flagged") Pill("Approve", main = true, enabled = !m.busy) { approving = t } else Pill("Try again", main = true, enabled = !m.busy) { m.act(Kind.Plex2Jellyfin, "Trying again") { task("retry", t) } }
                            Pill("Skip", enabled = !m.busy) { m.act(Kind.Plex2Jellyfin, "Skipped") { task("cancel", t) } }
                        }
                    }
                }
            }
        }
        val waiting = held.value.orEmpty()
        if (waiting.isNotEmpty()) item("held") { Section("Files it could not move yet", count(waiting.size)) }
        itemsIndexed(waiting) { n, f ->
            GroupedRow(n, waiting.size) {
                Column(Modifier.padding(16.dp, 12.dp), Arrangement.spacedBy(4.dp)) {
                    Text(f.path.substringAfterLast('/'), color = p.text, style = Type.title)
                    Text(f.error, color = p.badText, style = Type.small)
                    Text("Tried ${f.failures} times" + (epoch(f.until)?.let { ", next at ${clock(it)}" } ?: ""), color = p.text2, style = Type.small)
                }
            }
        }
        if (held.problem != null) item { Text(held.problem, Modifier.padding(20.dp, 8.dp), p.badText, style = Type.small) }
        if (m.tasks.isEmpty() && waiting.isEmpty() && held.value != null) item { Text("Nothing needs you.", Modifier.padding(20.dp, 10.dp), p.text2, style = Type.body) }
        item("find") {
            Section("Where did a file go?")
            Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                OutlinedTextField(words, { words = it }, Modifier.weight(1f), label = { Text("Part of its name") }, singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search), keyboardActions = KeyboardActions { ask() })
                Square(Icons.search, "Search", main = true) { ask() }
            }
            if (asked.isNotEmpty() && trace.value.orEmpty().isEmpty()) Text(trace.problem ?: if (trace.value == null) "Searching" else "No file with that in its name.", Modifier.padding(20.dp, 12.dp), p.text2, style = Type.body)
        }
        val found = trace.value.orEmpty()
        if (found.isNotEmpty()) item { Spacer(Modifier.height(12.dp)) }
        itemsIndexed(found) { n, f ->
            GroupedRow(n, found.size) {
                Column(Modifier.padding(16.dp, 12.dp), Arrangement.spacedBy(4.dp)) {
                    Text(f.file, color = p.text2, style = Type.small.copy(fontFamily = Mono))
                    if (f.target.isNotEmpty()) Text(f.target, color = p.text, style = Type.body)
                    if (f.error.isNotEmpty()) Text(f.error, color = p.badText, style = Type.small)
                    Text(listOf(f.outcome.replace('_', ' ').replaceFirstChar { it.uppercase() }, epoch(f.at)?.let { "${day(it)}, ${clock(it)}" }.orEmpty()).filter { it.isNotEmpty() }.joinToString(". "), color = p.text2, style = Type.small)
                }
            }
        }
    }
    approving?.let { t -> Confirm("Approve this?", (listOf(t.what) + t.about).joinToString("\n") + "\n\nPlex2Jellyfin will carry it out, which can move or delete files.", "Approve", { approving = null }) { m.act(Kind.Plex2Jellyfin, "Approved") { task("approve", t) } } }
}

private fun epoch(time: String): Long? = runCatching { Instant.parse(time).epochSecond }.getOrNull()?.takeIf { it > 0 }
