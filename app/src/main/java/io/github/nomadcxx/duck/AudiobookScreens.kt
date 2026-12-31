package io.github.nomadcxx.duck

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** Services card for configuring abook.link + optional NZBKing / EasyNews accounts. */
@Composable
fun AbookCard(m: DuckModel) {
    val p = LocalPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf(false) }
    val cfg = m.abook
    val active = cfg?.configured == true

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(p.low).padding(18.dp),
        Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(p.tint), Alignment.Center) {
                Icon(Icons.audio, null, Modifier.size(18.dp), p.onTint)
            }
            Column(Modifier.weight(1f)) {
                Text("Audiobooks", color = p.text, style = Type.title)
                Text("abook.link", color = p.text2, style = Type.small)
            }
            if (active) {
                Text(
                    "Ready",
                    Modifier.clip(RoundedCornerShape(99.dp)).background(p.high).padding(horizontal = 10.dp, vertical = 4.dp),
                    p.goodInk,
                    style = Type.small,
                )
            }
        }
        if (active) {
            val indexers = buildList {
                if (cfg.hasNzbKing) add("NZBKing")
                add("NZBIndex")
                if (cfg.hasEasyNews) add("EasyNews")
                add("Binsearch")
            }.joinToString(" · ")
            Text(
                "Browse release boards from Home → Books. Resolves via $indexers into NZBduck (${cfg.category.ifEmpty { "audio" }}).",
                color = p.text2,
                style = Type.small,
            )
        } else {
            Text(
                "Add an abook.link developer key to browse major release boards, unlock releases and send NZBs straight to NZBduck without a companion daemon.",
                color = p.text2,
                style = Type.small,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(if (active) "Settings" else "Configure", Modifier.weight(1f), main = !active) { editing = true }
            if (active) {
                Pill("Remove") {
                    scope.launch {
                        m.saveAbook(null)
                        m.notice = Notice("Removed abook.link")
                    }
                }
            } else {
                Pill("Open site") {
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, "https://abook.link/".toUri()))
                    } catch (_: android.content.ActivityNotFoundException) {
                        m.notice = Notice("There is no browser to open it.")
                    }
                }
            }
        }
    }
    if (editing) AbookSetupSheet(m) { editing = false }
}

@Composable
private fun AbookSetupSheet(m: DuckModel, close: () -> Unit) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    val existing = m.abook ?: AbookConfig()
    var apiKey by remember { mutableStateOf(existing.apiKey) }
    var endpoint by remember { mutableStateOf(existing.endpoint.ifEmpty { "https://abook.link/" }) }
    var category by remember { mutableStateOf(existing.category.ifEmpty { "audio" }) }
    var kingUser by remember { mutableStateOf(existing.nzbKingUser) }
    var kingPass by remember { mutableStateOf(existing.nzbKingPass) }
    var easyUser by remember { mutableStateOf(existing.easyNewsUser) }
    var easyPass by remember { mutableStateOf(existing.easyNewsPass) }
    var showAdvanced by remember { mutableStateOf(existing.hasNzbKing || existing.hasEasyNews) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val knownCats = remember(m.categories) {
        (listOf("audio") + m.categories).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    Sheet(close) {
        Column(
            Modifier.fillMaxWidth(),
            Arrangement.spacedBy(10.dp),
        ) {
            SheetTitle("abook.link Audiobooks")
            Text(
                "Create a \"Look up and unlock\" API key in your abook.link account settings. Credentials are encrypted with Android Keystore.",
                Modifier.padding(horizontal = 6.dp),
                p.text2,
                style = Type.small,
            )
            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it; error = null },
                label = { Text("abook.link API key (abook_…)") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth(),
            )
            Text("NZBduck category", Modifier.padding(start = 6.dp, top = 4.dp), p.text, style = Type.section)
            Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                knownCats.forEach { cat ->
                    Chip(cat, category.equals(cat, ignoreCase = true), slim = true) { category = cat }
                }
            }
            OutlinedTextField(
                value = category,
                onValueChange = { category = it },
                label = { Text("Category name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "NZBIndex and Binsearch work automatically with no account. Add NZBKing or EasyNews below to find older posts.",
                Modifier.padding(start = 6.dp, end = 6.dp, top = 2.dp),
                p.text2,
                style = Type.small,
            )
            SheetRow(
                Icons.tune,
                if (showAdvanced) "Hide NZBKing, EasyNews & host" else "NZBKing, EasyNews & custom host",
                if (kingUser.isNotBlank() || easyUser.isNotBlank()) "Configured" else "Optional",
            ) { showAdvanced = !showAdvanced }

            if (showAdvanced) {
                Text("NZBKing (free account)", Modifier.padding(start = 6.dp, top = 4.dp), p.text, style = Type.section)
                OutlinedTextField(
                    value = kingUser,
                    onValueChange = { kingUser = it; error = null },
                    label = { Text("NZBKing username") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = kingPass,
                    onValueChange = { kingPass = it; error = null },
                    label = { Text("NZBKing password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("EasyNews (optional)", Modifier.padding(start = 6.dp, top = 4.dp), p.text, style = Type.section)
                OutlinedTextField(
                    value = easyUser,
                    onValueChange = { easyUser = it; error = null },
                    label = { Text("EasyNews username") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = easyPass,
                    onValueChange = { easyPass = it; error = null },
                    label = { Text("EasyNews password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it; error = null },
                    label = { Text("abook.link host") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            error?.let { msg ->
                Text(
                    msg,
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.badBg).padding(12.dp),
                    p.badText,
                    style = Type.small,
                )
            }

            Row(Modifier.fillMaxWidth().padding(top = 6.dp), Arrangement.spacedBy(8.dp)) {
                Pill("Cancel", Modifier.weight(1f), enabled = !saving, onClick = close)
                Pill(if (saving) "Checking…" else "Save & verify", Modifier.weight(1f), main = true, enabled = !saving && apiKey.isNotBlank()) {
                    val hasHalfKing = kingUser.isNotBlank() xor kingPass.isNotBlank()
                    val hasHalfEasy = easyUser.isNotBlank() xor easyPass.isNotBlank()
                    if (hasHalfKing) { error = "Enter both NZBKing username and password, or leave both blank."; return@Pill }
                    if (hasHalfEasy) { error = "Enter both EasyNews username and password, or leave both blank."; return@Pill }
                    saving = true
                    error = null
                    scope.launch {
                        val cfg = AbookConfig(
                            endpoint = endpoint.trim().ifEmpty { "https://abook.link/" },
                            apiKey = apiKey.trim(),
                            category = category.trim().ifEmpty { "audio" },
                            nzbKingUser = kingUser.trim(),
                            nzbKingPass = kingPass,
                            easyNewsUser = easyUser.trim(),
                            easyNewsPass = easyPass,
                        )
                        val problem = m.saveAbook(cfg)
                        saving = false
                        if (problem == null) {
                            m.notice = Notice("Connected abook.link")
                            close()
                        } else {
                            error = problem
                        }
                    }
                }
            }
        }
    }
}

/** Audiobooks release board browser and search embedded inside Home → Books. */
@Composable
fun AudiobooksFeed(m: DuckModel) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current

    var boardName by rememberSaveable { mutableStateOf(AbookBoard.SciFi.name) }
    val board = remember(boardName) { AbookBoard.entries.find { it.name == boardName } ?: AbookBoard.SciFi }
    var query by rememberSaveable { mutableStateOf("") }
    var activeQuery by rememberSaveable { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<AbookEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    val boardItems = m.abookBoards[board].orEmpty()
    val canLoadMore = activeQuery.isEmpty() && !m.abookCursors[board].isNullOrEmpty()
    val shown = if (activeQuery.isNotEmpty()) searchResults else boardItems

    suspend fun fetchBoard(target: AbookBoard, force: Boolean = false) {
        if (!force && m.abookBoards[target] != null) return
        loading = true
        problem = null
        problem = attempt { m.loadAbookBoard(target, more = false) }
        loading = false
    }

    suspend fun runSearch(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) {
            activeQuery = ""
            searchResults = emptyList()
            fetchBoard(board, force = false)
            return
        }
        activeQuery = clean
        loading = true
        problem = null
        problem = attempt { searchResults = m.searchAbooks(clean) }
        loading = false
    }

    LaunchedEffect(board, m.abook) {
        if (activeQuery.isEmpty()) fetchBoard(board, force = false)
    }

    Pull({
        if (activeQuery.isNotEmpty()) runSearch(activeQuery) else fetchBoard(board, force = true)
    }) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item("search") {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search abook.link audiobooks") },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.search, null, Modifier.size(18.dp), p.text2) },
                    trailingIcon = {
                        if (query.isNotEmpty() || activeQuery.isNotEmpty()) {
                            IconButton({
                                query = ""
                                scope.launch { runSearch("") }
                            }) { Icon(Icons.cross, "Clear search", Modifier.size(18.dp), p.text2) }
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        keyboard?.hide()
                        scope.launch { runSearch(query) }
                    }),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }

            item("boards") {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
                    Arrangement.spacedBy(8.dp),
                ) {
                    AbookBoard.entries.forEach { b ->
                        Chip(b.label, activeQuery.isEmpty() && b == board, slim = true) {
                            query = ""
                            activeQuery = ""
                            boardName = b.name
                        }
                    }
                }
            }

            if (activeQuery.isNotEmpty()) {
                item("searchHeader") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Results for \"$activeQuery\"",
                            Modifier.weight(1f).semantics { heading() },
                            p.text,
                            style = Type.section,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text("${shown.size}", color = p.text2, style = Type.small)
                    }
                }
            }

            problem?.let { err ->
                item("error") {
                    Column(
                        Modifier.padding(16.dp, 8.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(p.badBg).padding(16.dp),
                        Arrangement.spacedBy(10.dp),
                    ) {
                        Text(err, color = p.badText, style = Type.body)
                        Pill("Try again") {
                            scope.launch {
                                if (activeQuery.isNotEmpty()) runSearch(activeQuery) else fetchBoard(board, force = true)
                            }
                        }
                    }
                }
            }

            if (loading && shown.isEmpty()) {
                item("loading") {
                    Box(Modifier.fillMaxWidth().padding(48.dp), Alignment.Center) {
                        CircularProgressIndicator(color = p.orange)
                    }
                }
            } else if (!loading && problem == null && shown.isEmpty()) {
                item("empty") {
                    Empty(
                        if (activeQuery.isNotEmpty()) "No matching audiobooks" else "No releases in ${board.label}",
                        if (activeQuery.isNotEmpty()) "Try a shorter title or author name." else "Pull down to check abook.link again.",
                    )
                }
            } else {
                items(shown, key = { it.id }) { entry ->
                    AudiobookRow(entry, showBoard = activeQuery.isNotEmpty()) {
                        m.open(Place.Audiobook(entry))
                    }
                }
            }

            if (canLoadMore) {
                item("more") {
                    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), Alignment.Center) {
                        Pill(if (loadingMore) "Loading more…" else "Load more", enabled = !loadingMore) {
                            loadingMore = true
                            scope.launch {
                                problem = attempt { m.loadAbookBoard(board, more = true) }
                                loadingMore = false
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AudiobookRow(entry: AbookEntry, showBoard: Boolean, onOpen: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(p.low)
            .clickable(onClickLabel = "Open audiobook", role = Role.Button, onClick = onOpen)
            .padding(14.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(p.high),
            Alignment.Center,
        ) {
            Icon(Icons.audio, null, Modifier.size(22.dp), p.orangeInk)
        }
        Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
            Text(entry.title, color = p.text, style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val credits = listOfNotNull(
                entry.author.ifEmpty { null },
                entry.narrator.ifEmpty { null }?.let { "Narrated by $it" },
            ).joinToString(" · ")
            if (credits.isNotEmpty()) {
                Text(credits, color = p.text2, style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val meta = buildList {
                if (entry.format.isNotEmpty()) add(entry.format)
                if (showBoard && entry.boardName.isNotEmpty()) add(entry.boardName)
                entry.publishedAt?.let { add(relativeDate(it)) }
            }
            if (meta.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    meta.forEachIndexed { idx, label ->
                        if (idx == 0 && entry.format.isNotEmpty()) {
                            Text(
                                label,
                                Modifier.clip(RoundedCornerShape(6.dp)).background(p.high).padding(horizontal = 6.dp, vertical = 2.dp),
                                p.text,
                                style = Type.tab,
                            )
                        } else {
                            Text(label, color = p.text2, style = Type.small)
                        }
                    }
                }
            }
        }
        Icon(Icons.next, null, Modifier.size(18.dp), p.text2)
    }
}

/** Detail page for one abook.link audiobook with live Unlock -> Indexer Search -> NZBduck send flow. */
@Composable
fun AudiobookPage(m: DuckModel, initial: AbookEntry, toUsenet: () -> Unit) {
    val p = LocalPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var entry by remember(initial.id) { mutableStateOf(m.abookDetails[initial.id] ?: initial) }
    var loadingDetails by remember(initial.id) { mutableStateOf(!entry.detailed) }
    var detailProblem by remember(initial.id) { mutableStateOf<String?>(null) }

    var category by remember(initial.id, m.abook?.category) { mutableStateOf(m.abook?.category?.ifEmpty { "audio" } ?: "audio") }
    var grabbing by remember(initial.id) { mutableStateOf(false) }
    var sent by remember(initial.id) { mutableStateOf(false) }
    var grabError by remember(initial.id) { mutableStateOf<String?>(null) }
    val steps = remember(initial.id) { mutableStateListOf<GrabStep>() }

    val knownCats = remember(m.categories, category) {
        (listOf(category, "audio") + m.categories).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    LaunchedEffect(initial.id) {
        if (!entry.detailed) {
            loadingDetails = true
            detailProblem = attempt { entry = m.loadAbookDetails(entry) }
            loadingDetails = false
        }
    }

    fun recordStep(step: GrabStep) {
        val idx = steps.indexOfFirst { it.key == step.key }
        if (idx >= 0) steps[idx] = step else steps += step
    }

    Column(Modifier.fillMaxSize()) {
        PageTop(m, "Audiobook")
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item("hero") {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(p.low).padding(16.dp),
                    Arrangement.spacedBy(14.dp),
                    Alignment.Top,
                ) {
                    if (entry.coverUrl.isNotEmpty()) {
                        AsyncImage(
                            model = ImageRequest.Builder(context).data(entry.coverUrl).build(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(96.dp).clip(RoundedCornerShape(14.dp)).background(p.high),
                        )
                    } else {
                        Tile("audio", 96.dp, 96.dp)
                    }
                    Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                        Text(entry.title, color = p.text, style = Type.title)
                        if (entry.author.isNotEmpty()) Text(entry.author, color = p.text2, style = Type.body)
                        if (entry.narrator.isNotEmpty()) Text("Narrated by ${entry.narrator}", color = p.text2, style = Type.small)
                        val facts = buildList {
                            if (entry.format.isNotEmpty()) add(entry.format)
                            if (entry.duration.isNotEmpty()) add(entry.duration)
                            if (entry.sizeBytes > 0) add(size(entry.sizeBytes))
                            if (entry.boardName.isNotEmpty()) add(entry.boardName)
                            entry.publishedAt?.let { add(relativeDate(it)) }
                        }
                        if (facts.isNotEmpty()) {
                            Text(facts.joinToString(" · "), Modifier.padding(top = 4.dp), p.text2, style = Type.small)
                        }
                    }
                }
            }

            if (loadingDetails) {
                item("detLoad") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                        Arrangement.spacedBy(10.dp),
                        Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = p.orange)
                        Text("Loading cover and release details…", color = p.text2, style = Type.small)
                    }
                }
            }

            detailProblem?.let { msg ->
                item("detErr") {
                    Text(msg, Modifier.padding(horizontal = 6.dp), p.text2, style = Type.small)
                }
            }

            item("actions") {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(p.low).padding(16.dp),
                    Arrangement.spacedBy(12.dp),
                ) {
                    if (!m.has(Kind.NZBduck)) {
                        Text("Connect NZBduck in Services to unlock and download audiobooks.", color = p.badText, style = Type.body)
                    } else {
                        Text("NZBduck category", color = p.text, style = Type.section)
                        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                            knownCats.forEach { cat ->
                                Chip(cat, category.equals(cat, ignoreCase = true), slim = true) { category = cat }
                            }
                        }
                        Pill(
                            text = when {
                                grabbing -> "Unlocking & finding NZB…"
                                sent -> "Send again to NZBduck"
                                else -> "Unlock & send to NZBduck"
                            },
                            modifier = Modifier.fillMaxWidth(),
                            main = !sent,
                            enabled = !grabbing,
                        ) {
                            grabbing = true
                            sent = false
                            grabError = null
                            steps.clear()
                            scope.launch {
                                val res = m.grabAudiobook(entry, category) { step -> recordStep(step) }
                                grabbing = false
                                res.onSuccess { msg ->
                                    sent = true
                                    m.notice = Notice(msg)
                                }.onFailure { err ->
                                    grabError = err.message ?: "Could not grab this audiobook."
                                }
                            }
                        }
                    }

                    if (steps.isNotEmpty()) {
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.high).padding(12.dp),
                            Arrangement.spacedBy(8.dp),
                        ) {
                            steps.forEach { st ->
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    when (st.state) {
                                        GrabState.Running -> CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = p.orange)
                                        GrabState.Done -> Icon(Icons.check, null, Modifier.size(16.dp), p.goodInk)
                                        GrabState.Missed -> Icon(Icons.cross, null, Modifier.size(15.dp), p.text2)
                                        GrabState.Failed -> Icon(Icons.warn, null, Modifier.size(16.dp), p.badText)
                                    }
                                    Text(
                                        st.text,
                                        color = when (st.state) {
                                            GrabState.Done -> p.goodInk
                                            GrabState.Failed -> p.badText
                                            else -> p.text
                                        },
                                        style = Type.small,
                                    )
                                }
                            }
                        }
                    }

                    grabError?.let { err ->
                        Text(
                            err,
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.badBg).padding(12.dp),
                            p.badText,
                            style = Type.small,
                        )
                    }

                    if (sent) {
                        Pill("Open Usenet queue", Modifier.fillMaxWidth(), main = true, onClick = toUsenet)
                    }
                }
            }

            if (entry.description.isNotEmpty()) {
                item("desc") {
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(p.low).padding(16.dp),
                        Arrangement.spacedBy(8.dp),
                    ) {
                        Text("About this release", Modifier.semantics { heading() }, p.text, style = Type.section)
                        Text(entry.description, color = p.text2, style = Type.body)
                    }
                }
            }

            if (entry.sourceUrl.isNotEmpty()) {
                item("open") {
                    Pill("Open thread on abook.link", Modifier.fillMaxWidth()) {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, entry.sourceUrl.toUri()))
                        } catch (_: android.content.ActivityNotFoundException) {
                            m.notice = Notice("There is no browser to open it.")
                        }
                    }
                }
            }
        }
    }
}

private fun relativeDate(instant: Instant): String {
    val now = Instant.now()
    val hours = ChronoUnit.HOURS.between(instant, now)
    val days = ChronoUnit.DAYS.between(instant, now)
    return when {
        hours < 1 -> "Just now"
        hours < 24 -> "${hours}h ago"
        days < 7 -> "${days}d ago"
        else -> DateTimeFormatter.ofPattern("d MMM yyyy").withZone(ZoneId.systemDefault()).format(instant)
    }
}
