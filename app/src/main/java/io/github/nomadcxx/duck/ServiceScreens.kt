package io.github.nomadcxx.duck

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant

@Composable
fun Services(m: DuckModel, onEdit: (Kind) -> Unit, show: (Over) -> Unit) {
    val p = LocalPalette.current
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(notificationsAllowed(context)) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) {
                allowed = notificationsAllowed(context)
                syncAlertSchedule(context)
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp, 8.dp), Arrangement.spacedBy(10.dp)) {
        Group("Services")
        Kind.entries.forEach { k ->
            val link = m.links[k]
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(p.low).padding(18.dp, 14.dp), Arrangement.spacedBy(6.dp)) {
                Row(Modifier.heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Lockup(k, Modifier.weight(1f), 40.dp)
                    if (link == null) Pill("Connect", main = true) { onEdit(k) }
                    else TextButton({ onEdit(k) }, Modifier.heightIn(min = 48.dp)) { Text("Change", color = p.orangeInk) }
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
                if (link != null && k == Kind.Plex2Jellyfin) Pill("Open", Modifier.fillMaxWidth()) { m.open(Place.Plex) }
            }
        }
        Group("Discover")
        TmdbCard(m)
        AbookCard(m)
        Group("App")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(p.low).padding(12.dp, 4.dp, 12.dp, 18.dp)) {
            Picks("Theme", listOf("system" to "Like the phone", "dark" to "Dark", "light" to "Light"), m.theme) { m.useTheme(it) }
            Spacer(Modifier.height(10.dp))
            SheetRow(Icons.film, "Library") { m.open(Place.Library()) }
            SheetRow(Icons.home, "Customise Home") { show(Over.HomeRows) }
            SheetRow(Icons.list, "Navigation", normalizeTabName(m.firstTab)) { show(Over.Navigation) }
            SheetRow(Icons.now, "Widgets") { show(Over.Widgets) }
            val notifyLabel = when {
                !m.notify.enabled -> "Off"
                !allowed -> "Off in Android"
                m.notify.minutes == 60 -> "Hourly"
                else -> "Every ${m.notify.minutes} min"
            }
            SheetRow(Icons.bell, "Notifications", notifyLabel) { show(Over.Notifications) }
            LockRow(m)
            BackupRows(m)
        }
    }
}

@Composable
private fun Group(name: String) = Text(name, Modifier.padding(start = 4.dp, top = 12.dp).semantics { heading() }, LocalPalette.current.text, style = Type.section)

/** Asks for a fingerprint, a face or the phone's own lock. */
fun unlock(context: android.content.Context, why: String, done: () -> Unit) {
    val at = android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK or android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
    android.hardware.biometrics.BiometricPrompt.Builder(context).setTitle(why).setAllowedAuthenticators(at).build()
        .authenticate(android.os.CancellationSignal(), context.mainExecutor, object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult) = done()
        })
}

@Composable
fun WidgetsSheet(m: DuckModel, close: () -> Unit) {
    val p = LocalPalette.current
    val context = LocalContext.current
    var pinFeedback by remember { mutableStateOf<String?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var feedbackError by remember { mutableStateOf(false) }

    fun say(msg: String, isError: Boolean = false) {
        feedback = msg
        feedbackError = isError
    }

    fun pin(target: Class<*>) {
        val manager = android.appwidget.AppWidgetManager.getInstance(context)
        pinFeedback = if (!manager.requestPinAppWidget(ComponentName(context, target), null, null)) {
            "Hold the home screen and choose Widgets to add it."
        } else null
    }
    Sheet(close) {
        SheetTitle("Widgets")
        Text("Add to home screen", Modifier.padding(start = 6.dp, bottom = 4.dp), p.text, style = Type.section)
        SheetRow(Icons.now, "Downloads widget", "Speed, active items & pause") { pin(Widget::class.java) }
        SheetRow(Icons.calendar, "Coming up widget", "Posters, episodes & air times") { pin(UpcomingWidget::class.java) }
        pinFeedback?.let { msg ->
            Text(
                msg,
                Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(14.dp))
                    .background(p.high).padding(12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                p.text,
                style = Type.small,
            )
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        var clear by remember { mutableFloatStateOf(m.widgets.clear.toFloat()) }
        Row(Modifier.padding(horizontal = 6.dp)) {
            Text("Glass", Modifier.weight(1f).semantics { heading() }, p.text, style = Type.section)
            Text("${clear.toInt()}% see-through", color = p.text2, style = Type.small)
        }
        Slider(clear, { clear = it }, Modifier.padding(horizontal = 6.dp).semantics { contentDescription = "How see-through the widgets are" }, valueRange = 0f..MAX_CLEAR.toFloat(), steps = MAX_CLEAR / 10 - 1,
            onValueChangeFinished = { m.useWidgets(m.widgets.copy(clear = clear.toInt())) })
        Text("On a very bright wallpaper, 20% is easier to read.", Modifier.padding(horizontal = 6.dp), p.text2, style = Type.small)
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text("Downloads widget", Modifier.padding(start = 6.dp, bottom = 4.dp), p.text, style = Type.section)
        Tick("Show active queue items", m.widgets.downloadDetails) {
            feedback = null
            m.useWidgets(m.widgets.copy(downloadDetails = it))
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Picks("Coming up includes", listOf("all" to "Shows & movies", "shows" to "Shows", "movies" to "Movies"), m.widgets.upcomingKind) {
            feedback = null
            m.useWidgets(m.widgets.copy(upcomingKind = it))
        }
        Picks("Look ahead", listOf("7" to "7 days", "14" to "14 days", "30" to "30 days"), "${m.widgets.upcomingDays.coerceIn(7, 30)}") {
            feedback = null
            m.useWidgets(m.widgets.copy(upcomingDays = it.toInt()))
        }
        Spacer(Modifier.height(6.dp))
        Tick("Show titles on home screen", m.widgets.upcomingTitles && !m.lock) { on ->
            if (m.lock) say("Turn off Lock DUCK in Settings to show titles on widgets.", isError = true)
            else {
                feedback = null
                m.useWidgets(m.widgets.copy(upcomingTitles = on))
            }
        }
        Tick("Show posters", m.widgets.upcomingPosters && m.widgets.upcomingTitles && !m.lock) { on ->
            when {
                m.lock -> say("Turn off Lock DUCK in Settings to show posters on widgets.", isError = true)
                !m.widgets.upcomingTitles -> say("Turn on \"Show titles on home screen\" first to show posters.", isError = false)
                else -> {
                    feedback = null
                    m.useWidgets(m.widgets.copy(upcomingPosters = on))
                }
            }
        }
        Text(
            when {
                m.lock -> "Titles, posters and home-screen pause stay hidden while Lock DUCK is on."
                !m.widgets.upcomingTitles -> "Posters stay hidden while titles on the home screen are turned off."
                else -> "Tap any item in the Coming up widget to open it directly in DUCK."
            },
            Modifier.padding(start = 6.dp, end = 6.dp, bottom = 8.dp),
            p.text2,
            style = Type.small,
        )
        feedback?.let { msg ->
            Text(
                msg,
                Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(14.dp))
                    .background(if (feedbackError) p.badBg else p.high).padding(12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                if (feedbackError) p.badText else p.text,
                style = Type.small,
            )
        }
        SheetRow(Icons.retry, "Refresh widgets now") {
            refreshWidgets(context)
            say("Refreshing widgets…", isError = false)
        }
    }
}

@Composable
fun NotificationsSheet(m: DuckModel, close: () -> Unit) {
    val p = LocalPalette.current
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(notificationsAllowed(context)) }
    var pendingMinutes by remember { mutableStateOf<Int?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) {
                allowed = notificationsAllowed(context)
                if (allowed) feedback = null
                syncAlertSchedule(context)
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = granted && notificationsAllowed(context)
        val minutes = pendingMinutes
        pendingMinutes = null
        if (allowed && minutes != null) {
            feedback = null
            m.useNotify(m.notify.copy(enabled = true, minutes = minutes))
        } else if (minutes != null) {
            feedback = "Allow notifications for DUCK in Android settings first."
        }
    }
    fun openSettings() {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        runCatching { context.startActivity(intent) }.onFailure { feedback = "Could not open Android notification settings." }
    }
    val selected = if (m.notify.enabled) "${m.notify.minutes}" else "0"
    Sheet(close) {
        SheetTitle("Notifications")
        feedback?.let { msg ->
            Text(
                msg,
                Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(RoundedCornerShape(14.dp)).background(p.badBg).padding(12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                p.badText,
                style = Type.small,
            )
            Pill("Open Android settings", Modifier.fillMaxWidth().padding(bottom = 10.dp), main = true) { openSettings() }
        }
        Picks("Check every", listOf("0" to "Off", "15" to "15 min", "30" to "30 min", "60" to "1 hour"), selected) { choice ->
            val minutes = choice.toInt()
            if (minutes == 0) {
                feedback = null
                m.useNotify(m.notify.copy(enabled = false))
            } else if (notificationsAllowed(context)) {
                allowed = true
                feedback = null
                m.useNotify(m.notify.copy(enabled = true, minutes = minutes))
            } else {
                pendingMinutes = minutes
                ask.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (m.notify.enabled && !allowed && feedback == null) {
            Text("Notifications are turned off in Android settings.", Modifier.padding(6.dp, 10.dp), p.badText, style = Type.small)
            Pill("Open Android settings", Modifier.fillMaxWidth().padding(bottom = 8.dp), main = true) { openSettings() }
        }
        if (m.notify.enabled) {
            Spacer(Modifier.height(8.dp))
            Tick("Finished downloads", m.notify.finished) { m.useNotify(m.notify.copy(finished = it)) }
            Tick("Failed or password-held downloads", m.notify.failed) { m.useNotify(m.notify.copy(failed = it)) }
            Tick("Sonarr and Radarr import problems", m.notify.attention) { m.useNotify(m.notify.copy(attention = it)) }
        }
        Text(
            "Checks run in the background at approximate intervals to save battery. Lock screen alerts never show titles. For instant alerts, you can still use ntfy in NZBduck.",
            Modifier.padding(6.dp, 12.dp),
            p.text2,
            style = Type.small,
        )
    }
}

@Composable
private fun LockRow(m: DuckModel) {
    val context = LocalContext.current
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
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { to -> val w = saving; saving = null; if (to != null) if (w != null) m.backup(to, w) else m.notice = Notice("DUCK was closed in between. Try again.") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { from = it }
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
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(p.low).padding(18.dp), Arrangement.spacedBy(10.dp)) {
        androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.word_tmdb), "TMDB", Modifier.height(18.dp))
        Text(if (m.tmdb != null) "Supplies the lists on Home, with cast and streaming services." else "A free TMDB key adds more lists to Home, with genres, streaming services, cast and similar titles. Without one, Home uses Radarr and TVmaze.", color = p.text2, style = Type.small)
        Text("This product uses the TMDB API but is not endorsed or certified by TMDB.", color = p.text2, style = Type.small)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(if (m.tmdb != null) "Change key" else "Enter key", Modifier.weight(1f), main = m.tmdb == null) { asking = true }
            if (m.tmdb != null) Pill("Remove") { scope.launch { m.useTmdb(null) } }
            else Pill("Get a key") { try { context.startActivity(Intent(Intent.ACTION_VIEW, "https://www.themoviedb.org/settings/api".toUri())) } catch (_: android.content.ActivityNotFoundException) { m.notice = Notice("There is no browser to open it.") } }
        }
    }
    if (asking) Ask("TMDB key", "API key or read access token", "Save", "", secret = true, hidden = true, close = { asking = false }) { k -> scope.launch { m.notice = Notice(m.useTmdb(k) ?: "Home now uses TMDB") } }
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
        val context = LocalContext.current
        SheetTitle(t.title)
        Text("${t.says()}. ${size(t.size)}, ${t.seeds} seeding, ratio ${"%.2f".format(t.ratio)}.", Modifier.padding(start = 6.dp, end = 6.dp, bottom = 8.dp), p.text2, style = Type.body)
        fun run(done: String?, block: suspend Api.() -> Unit) { close(); m.act(Kind.QBittorrent, done, block = block) }
        if (t.stopped || t.broken) SheetRow(Icons.play, if (t.broken) "Try again" else "Resume") { run(if (t.broken) "Trying ${t.title} again" else null) { torrent("start", t) } } else SheetRow(Icons.pause, "Pause") { run("Paused ${t.title}") { torrent("stop", t) } }
        if (!t.done) SheetRow(Icons.top, "Move to top") { run("Moved ${t.title} to the top") { torrent("topPrio", t) } }
        SheetRow(Icons.tag, "Category", t.category.ifEmpty { "None" }) { show(Over.TorrentCategory(t)) }
        SheetRow(Icons.flag, "Tags", t.tagged.joinToString().ifEmpty { "None" }) { show(Over.TorrentTags(t)) }
        if (!t.done) SheetRow(Icons.play, if (t.forced) "Stop forcing it" else "Force start") { run(if (t.forced) "${t.title} waits its turn again" else "Forced ${t.title}") { torrent("setForceStart", t, "value" to "${!t.forced}") } }
        SheetRow(Icons.tune, "Speed limits", if (t.limit > 0) "${size(t.limit)}/s" else if (t.upLimit > 0) "Upload only" else "None") { show(Over.TorrentLimit(t)) }
        if (!t.done) SheetRow(Icons.list, if (t.inOrder) "Download in any order" else "Download in order") { run(if (t.inOrder) "${t.title} downloads in any order" else "${t.title} downloads from start to end") { torrent("toggleSequentialDownload", t) } }
        SheetRow(Icons.pen, "Rename") { show(Over.RenameTorrent(t)) }
        if (t.magnet.isNotEmpty()) SheetRow(Icons.copy, "Copy the magnet link") { copy(context, "Magnet link", t.magnet, sensitive = true); close(); m.notice = Notice("Copied") }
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
fun DropStuck(kind: Kind, i: ArrQueueItem, close: () -> Unit, go: (Boolean, Boolean) -> Unit) {
    var files by rememberSaveable { mutableStateOf(false) }
    var block by rememberSaveable { mutableStateOf(false) }
    Sheet(close) {
        SheetTitle("Remove ${ReleaseName.parse(i.title).title}?")
        Text("Remove this item from ${kind.label}’s queue.", style = Type.body)
        if (i.downloadId.isNotEmpty()) Tick("Also delete the download and its files", files) { files = it }
        Tick("Never pick this release again", block) { block = it }
        Pill(if (files) "Remove and delete files" else "Remove from queue", Modifier.fillMaxWidth().padding(top = 12.dp), main = true) {
            close()
            go(files, block)
        }
    }
}

/** First-class Torrents workspace used in the Torrents tab and standalone TorrentsPage. */
private val TORRENT_FILTERS = listOf("All", "Downloading", "Seeding", "Finished", "Paused", "Broken")

@Composable
fun TorrentsView(m: DuckModel, show: (Over) -> Unit, embedded: Boolean = false, active: Boolean = true) {
    val p = LocalPalette.current
    val owner = LocalLifecycleOwner.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(owner, active) {
        if (!active) return@LaunchedEffect
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(5_000)
                tick++
            }
        }
    }
    val read = load(m.links[Kind.QBittorrent]?.connection, tick, m.changes) { m.api(Kind.QBittorrent)?.torrents() }
    val transferRead = load(m.links[Kind.QBittorrent]?.connection, tick, m.changes) {
        m.api(Kind.QBittorrent)?.let { it.get<Transfer>("transfer/info") to (it.text("transfer/speedLimitsMode").trim() == "1") }
    }
    var last by remember { mutableStateOf<List<Torrent>?>(null) }
    var lastTransfer by remember { mutableStateOf<Pair<Transfer, Boolean>?>(null) }
    LaunchedEffect(read.value) { read.value?.let { last = it } }
    LaunchedEffect(transferRead.value) { transferRead.value?.let { lastTransfer = it } }
    var filter by rememberSaveable { mutableStateOf("All") }
    val all = read.value ?: last
    if (all == null) { Waiting(read, "Reading your torrents"); return }
    var group by rememberSaveable { mutableStateOf("") }
    val groups = remember(all) { (all.map { it.category }.filter { it.isNotEmpty() }.distinct().sorted() + all.flatMap { it.tagged }.distinct().sorted()).distinct() }
    val activeGroup = if (group in groups) group else ""
    var words by rememberSaveable { mutableStateOf("") }
    var order by rememberSaveable { mutableStateOf("Newest") }
    var sorting by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var dropping by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(picked.isNotEmpty()) { picked = emptySet() }
    val chosen = all.filter { it.hash in picked }
    val keptTorrents = m.kept.filter { it.parcel.kind == Kind.QBittorrent }
    val stuckTorrents = m.arr.toSortedMap().flatMap { (k, a) -> a.queue.filter { it.stuck && !it.downloadId.startsWith("SABnzbd_nzo_", ignoreCase = true) }.map { k to it } }
    val dlSpeed = lastTransfer?.first?.downSpeed ?: all.sumOf { it.dlspeed }
    val ulSpeed = lastTransfer?.first?.upSpeed ?: all.sumOf { it.upspeed }
    val slowMode = lastTransfer?.second == true
    val activeCount = all.count { !it.done && !it.stopped && !it.broken }
    val seedingCount = all.count { it.seeding }
    val running = all.filter { !it.stopped && !it.done && !it.broken }
    val paused = all.filter { it.stopped && !it.done && !it.broken }

    // Out of reach, an old speed would look like a current one.
    if (embedded && m.links[Kind.QBittorrent]?.problem == null) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Speed(dlSpeed)
                Text(
                    buildList {
                        add("Up ${size(ulSpeed)}/s")
                        if (activeCount > 0) add("$activeCount downloading")
                        else if (seedingCount > 0) add("$seedingCount seeding")
                        else add("${all.size} total")
                    }.joinToString(" · "),
                    color = p.text2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = Type.small,
                )
            }
            if (lastTransfer != null) {
                Toggle(if (slowMode) "Alt on" else "Alt", slowMode) {
                    m.act(Kind.QBittorrent, if (!slowMode) "Alternative limits on" else "Alternative limits off") {
                        form("transfer/setSpeedLimitsMode", "mode" to if (!slowMode) "1" else "0")
                    }
                }
            }
            Square(Icons.tune, "Speed and limits") { show(Over.Downloads) }
            if (running.isNotEmpty()) {
                Square(Icons.pause, "Pause downloading torrents") {
                    m.act(Kind.QBittorrent, "Paused ${count(running.size)}") { torrents("stop", running) }
                }
            } else if (paused.isNotEmpty()) {
                Square(Icons.play, "Resume paused torrents", main = true) {
                    m.act(Kind.QBittorrent, "Resumed ${count(paused.size)}") { torrents("start", paused) }
                }
            }
        }
    }

    if (chosen.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(16.dp, 2.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        Text("${chosen.size} picked", Modifier.weight(1f), p.text, style = Type.title)
        Square(Icons.play, "Resume them") { picked = emptySet(); m.act(Kind.QBittorrent, "Resumed ${count(chosen.size)}") { torrents("start", chosen) } }
        Square(Icons.pause, "Pause them") { picked = emptySet(); m.act(Kind.QBittorrent, "Paused ${count(chosen.size)}") { torrents("stop", chosen) } }
        Square(Icons.bin, "Delete them") { dropping = true }
        Square(Icons.cross, "Stop picking", plain = true) { picked = emptySet() }
    }
    if (dropping) AskWithTick("Delete ${count(chosen.size)}?", "They leave qBittorrent. The downloaded files stay unless you choose to delete them.", "Delete the files too", { if (it) "Delete with files" else "Delete" }, { dropping = false }) { files -> picked = emptySet(); m.act(Kind.QBittorrent, "Deleted ${count(chosen.size)}") { torrents("delete", chosen, "deleteFiles" to "$files") } }
    if (sorting) Sheet({ sorting = false }) { SheetTitle("Sort by"); listOf("Newest", "Name", "Largest", "Progress", "Ratio", "Speed").forEach { o -> Choice(o, o == order) { order = o; sorting = false } } }
    val shown = filterTorrents(all, filter, activeGroup, words, order)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        // These scroll away with the list, so it gets the screen.
        item("filters") {
            Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup().padding(16.dp, 2.dp), Arrangement.spacedBy(8.dp)) {
                TORRENT_FILTERS.forEach { f ->
                    val n = if (f == "All") 0 else filterTorrents(all, f, "", "", order).size
                    // An empty choice only takes room, unless it is the one that is on.
                    if (f == "All" || n > 0 || f == filter) Chip(if (n > 0) "$f $n" else f, f == filter, slim = true) { filter = f }
                }
            }
        }
        if (groups.isNotEmpty()) item("groups") {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
                groups.forEach { g -> Chip(g, g == activeGroup, slim = true, role = Role.Checkbox) { group = if (g == activeGroup) "" else g } }
            }
        }
        item("find") {
            Row(Modifier.fillMaxWidth().padding(16.dp, 2.dp, 16.dp, 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                OutlinedTextField(words, { words = it }, Modifier.weight(1f), placeholder = { Text(if (all.size == 1) "Filter 1 torrent" else "Filter ${all.size} torrents") }, singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
                Square(Icons.tune, "Sort") { sorting = true }
            }
        }
        if (embedded) {
            itemsIndexed(keptTorrents, { _, k -> "tk" + k.id }) { _, k -> Attention(Icons.retry, k.parcel.title, k.why.ifEmpty { "Kept on the phone until qBittorrent answers." }, "Open", quiet = true) { show(Over.OfKept(k.id)) } }
            itemsIndexed(all.filter { it.broken }, { _, t -> "tb" + t.hash }) { _, t -> Attention(Icons.warn, "${t.title} stopped", t.says() + " in qBittorrent.", "Open", quiet = true) { m.open(Place.OfTorrent(t.hash)) } }
            itemsIndexed(stuckTorrents, { _, s -> "ts${s.first}${s.second.id}" }) { _, (k, s) -> Attention(Icons.warn, "${ReleaseName.parse(s.title).title} is stuck", "${k.label} could not import it.", "See why") { show(Over.Stuck(k, s)) } }
        }
        itemsIndexed(shown, { _, t -> t.hash }) { n, t ->
            GroupedRow(n, shown.size, Modifier.animateItem()) {
                Box(Modifier.background(if (t.hash in picked) p.tint else androidx.compose.ui.graphics.Color.Transparent)) {
                    TorrentRow(m, t, { picked = picked + t.hash }) {
                        if (picked.isEmpty()) m.open(Place.OfTorrent(t.hash))
                        else picked = if (t.hash in picked) picked - t.hash else picked + t.hash
                    }
                }
            }
        }
        if (shown.isEmpty()) item { Empty("No torrents here", if (all.isEmpty()) "Tap + to add a magnet link or a torrent file." else "Change the filter to see the rest.") }
    }
}

@Composable
fun TorrentsPage(m: DuckModel, show: (Over) -> Unit) {
    PageTop(m, "Torrents", Kind.QBittorrent) { Square(Icons.plus, "Add a torrent", main = true) { m.incoming = Incoming(torrent = true) } }
    TorrentsView(m, show, embedded = false, active = true)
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
        itemsIndexed(waiting, { idx, f -> "h:$idx:${f.path}" }) { n, f ->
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
        itemsIndexed(found, { idx, f -> "f:$idx:${f.at}:${f.file}" }) { n, f ->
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
