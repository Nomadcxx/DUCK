package io.github.nomadcxx.duck

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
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
    var confirmingRemove by remember { mutableStateOf(false) }
    val cfg = m.abook
    val active = m.abookReady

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
        if (active && cfg != null) {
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
                Pill("Remove") { confirmingRemove = true }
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
    if (confirmingRemove) {
        Confirm(
            "Remove abook.link?",
            "DUCK forgets your abook.link API key and optional NZBKing / EasyNews accounts. Your accounts themselves are not changed.",
            "Remove",
            close = { confirmingRemove = false },
        ) {
            scope.launch {
                m.saveAbook(null)
                m.notice = Notice("Removed abook.link")
            }
        }
    }
}

@Composable
private fun AbookSetupSheet(m: DuckModel, close: () -> Unit) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val existing = m.abook
    val hasExistingKey = existing?.configured == true
    val hasExistingKing = existing?.hasNzbKing == true
    val hasExistingEasy = existing?.hasEasyNews == true

    // Never pre-fill stored secrets into editable fields; blank keeps the saved secret.
    var apiKey by remember { mutableStateOf("") }
    var showApiKey by remember { mutableStateOf(false) }
    var endpoint by remember { mutableStateOf(existing?.endpoint?.ifEmpty { "https://abook.link/" } ?: "https://abook.link/") }
    var category by remember { mutableStateOf(existing?.category?.ifEmpty { "audio" } ?: "audio") }
    var kingUser by remember { mutableStateOf(existing?.nzbKingUser.orEmpty()) }
    var kingPass by remember { mutableStateOf("") }
    var showKingPass by remember { mutableStateOf(false) }
    var dropKing by remember { mutableStateOf(false) }
    var easyUser by remember { mutableStateOf(existing?.easyNewsUser.orEmpty()) }
    var easyPass by remember { mutableStateOf("") }
    var showEasyPass by remember { mutableStateOf(false) }
    var dropEasy by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(hasExistingKing || hasExistingEasy) }
    var saving by remember { mutableStateOf(false) }

    var error by remember { mutableStateOf<String?>(null) }
    var apiKeyError by remember { mutableStateOf<String?>(null) }
    var kingError by remember { mutableStateOf<String?>(null) }
    var easyError by remember { mutableStateOf<String?>(null) }
    var endpointError by remember { mutableStateOf<String?>(null) }

    val knownCats = remember(m.categories) {
        (listOf("audio") + m.categories).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    fun clearErrors() {
        error = null; apiKeyError = null; kingError = null; easyError = null; endpointError = null
    }

    fun submit() {
        if (saving) return
        keyboard?.hide()
        clearErrors()

        val effectiveKey = apiKey.trim().ifEmpty { existing?.apiKey.orEmpty() }
        if (!isValidAbookApiKey(effectiveKey)) {
            apiKeyError = if (effectiveKey.isEmpty()) "Enter your abook.link API key." else "API key should start with abook_ and contain no spaces."
            return
        }

        val finalKingUser = if (dropKing) "" else kingUser.trim()
        val finalKingPass = when {
            dropKing -> ""
            kingPass.isNotEmpty() -> kingPass
            hasExistingKing && finalKingUser.isNotEmpty() -> existing.nzbKingPass
            else -> ""
        }
        if (finalKingUser.isNotBlank() xor finalKingPass.isNotBlank()) {
            showAdvanced = true
            kingError = "Enter both NZBKing username and password, or leave both blank."
            return
        }

        val finalEasyUser = if (dropEasy) "" else easyUser.trim()
        val finalEasyPass = when {
            dropEasy -> ""
            easyPass.isNotEmpty() -> easyPass
            hasExistingEasy && finalEasyUser.isNotEmpty() -> existing.easyNewsPass
            else -> ""
        }
        if (finalEasyUser.isNotBlank() xor finalEasyPass.isNotBlank()) {
            showAdvanced = true
            easyError = "Enter both EasyNews username and password, or leave both blank."
            return
        }

        val cleanHost = endpoint.trim().ifEmpty { "https://abook.link/" }
        val hostCheck = try {
            parseAddress(cleanHost, requireHttps = false)
            null
        } catch (e: AddressProblem) {
            e.message ?: "Invalid host address."
        }
        if (hostCheck != null) {
            showAdvanced = true
            endpointError = hostCheck
            return
        }

        saving = true
        scope.launch {
            val cfg = AbookConfig(
                endpoint = cleanHost,
                apiKey = effectiveKey,
                category = category.trim().ifEmpty { "audio" },
                nzbKingUser = finalKingUser,
                nzbKingPass = finalKingPass,
                easyNewsUser = finalEasyUser,
                easyNewsPass = finalEasyPass,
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

    val canSubmit = !saving && (apiKey.isNotBlank() || hasExistingKey)

    Sheet(close = { if (!saving) close() }, canDismiss = !saving) {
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
                onValueChange = { apiKey = it; apiKeyError = null; error = null },
                label = { Text("abook.link API key (abook_…)") },
                isError = apiKeyError != null,
                supportingText = {
                    when {
                        apiKeyError != null -> Text(apiKeyError!!)
                        hasExistingKey -> Text("Leave blank to keep your saved API key.")
                    }
                },
                trailingIcon = if (apiKey.isNotEmpty()) ({
                    TextButton({ showApiKey = !showApiKey }) { Text(if (showApiKey) "Hide" else "Show", color = p.text) }
                }) else null,
                singleLine = true,
                visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Next,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Text("NZBduck category", Modifier.padding(start = 6.dp, top = 4.dp).semantics { heading() }, p.text, style = Type.section)
            Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup(), Arrangement.spacedBy(8.dp)) {
                knownCats.forEach { cat ->
                    Chip(cat, category.equals(cat, ignoreCase = true), slim = true) { category = cat }
                }
            }
            OutlinedTextField(
                value = category,
                onValueChange = { category = it },
                label = { Text("Category name") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    imeAction = if (showAdvanced) ImeAction.Next else ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { if (canSubmit) submit() }),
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
                if ((!dropKing && (kingUser.isNotBlank() || hasExistingKing)) || (!dropEasy && (easyUser.isNotBlank() || hasExistingEasy))) "Configured" else "Optional",
            ) { showAdvanced = !showAdvanced }

            if (showAdvanced) {
                Text("NZBKing (free account)", Modifier.padding(start = 6.dp, top = 4.dp), p.text, style = Type.section)
                if (hasExistingKing) {
                    Tick("Remove saved NZBKing account", dropKing) {
                        dropKing = it
                        if (it) { kingUser = ""; kingPass = ""; kingError = null }
                    }
                }
                if (!dropKing) {
                    OutlinedTextField(
                        value = kingUser,
                        onValueChange = { kingUser = it; kingError = null; error = null },
                        label = { Text("NZBKing username") },
                        isError = kingError != null,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = kingPass,
                        onValueChange = { kingPass = it; kingError = null; error = null },
                        label = { Text("NZBKing password") },
                        isError = kingError != null,
                        supportingText = {
                            when {
                                kingError != null -> Text(kingError!!)
                                hasExistingKing -> Text("Leave blank to keep saved password.")
                            }
                        },
                        trailingIcon = if (kingPass.isNotEmpty()) ({
                            TextButton({ showKingPass = !showKingPass }) { Text(if (showKingPass) "Hide" else "Show", color = p.text) }
                        }) else null,
                        singleLine = true,
                        visualTransformation = if (showKingPass) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Next),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Text("EasyNews (optional)", Modifier.padding(start = 6.dp, top = 4.dp), p.text, style = Type.section)
                if (hasExistingEasy) {
                    Tick("Remove saved EasyNews account", dropEasy) {
                        dropEasy = it
                        if (it) { easyUser = ""; easyPass = ""; easyError = null }
                    }
                }
                if (!dropEasy) {
                    OutlinedTextField(
                        value = easyUser,
                        onValueChange = { easyUser = it; easyError = null; error = null },
                        label = { Text("EasyNews username") },
                        isError = easyError != null,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = easyPass,
                        onValueChange = { easyPass = it; easyError = null; error = null },
                        label = { Text("EasyNews password") },
                        isError = easyError != null,
                        supportingText = {
                            when {
                                easyError != null -> Text(easyError!!)
                                hasExistingEasy -> Text("Leave blank to keep saved password.")
                            }
                        },
                        trailingIcon = if (easyPass.isNotEmpty()) ({
                            TextButton({ showEasyPass = !showEasyPass }) { Text(if (showEasyPass) "Hide" else "Show", color = p.text) }
                        }) else null,
                        singleLine = true,
                        visualTransformation = if (showEasyPass) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Next),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                OutlinedTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it; endpointError = null; error = null },
                    label = { Text("abook.link host") },
                    isError = endpointError != null,
                    supportingText = endpointError?.let { msg -> { Text(msg) } },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (canSubmit) submit() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            error?.let { msg ->
                Text(
                    msg,
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.badBg).padding(12.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    p.badText,
                    style = Type.small,
                )
            }

            Row(Modifier.fillMaxWidth().padding(top = 6.dp), Arrangement.spacedBy(8.dp)) {
                Pill("Cancel", Modifier.weight(1f), enabled = !saving, onClick = close)
                Pill(if (saving) "Checking…" else "Save & verify", Modifier.weight(1f), main = true, enabled = canSubmit, onClick = ::submit)
            }
        }
    }
}

/** Audiobooks release board browser and search embedded inside Home → Books. */
@Composable
fun AudiobooksFeed(m: DuckModel) {
    val p = LocalPalette.current
    val keyboard = LocalSoftwareKeyboardController.current

    val board = m.abookBoard
    val query = m.abookSearchQuery
    val activeQuery = m.abookActiveQuery
    val boardItems = m.abookBoards[board].orEmpty()
    val canLoadMore = activeQuery.isEmpty() && !m.abookCursors[board].isNullOrEmpty()
    val shown = if (activeQuery.isNotEmpty()) m.abookSearchResults else boardItems
    val loading = if (activeQuery.isNotEmpty()) m.abookSearching else m.abookBoardLoading
    val problem = if (activeQuery.isNotEmpty()) m.abookSearchProblem else m.abookBoardProblem

    LaunchedEffect(m.abook, board) {
        if (m.abookReady && m.abookActiveQuery.isEmpty() && m.abookBoards[board] == null && !m.abookBoardLoading) {
            m.selectAbookBoard(board, force = false)
        }
    }

    Pull({
        if (activeQuery.isNotEmpty()) m.runAbookSearch(activeQuery) else m.selectAbookBoard(board, force = true)
    }) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item("search") {
                OutlinedTextField(
                    value = query,
                    onValueChange = { m.updateAbookSearchQuery(it) },
                    placeholder = { Text("Search abook.link audiobooks") },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.search, null, Modifier.size(18.dp), p.text2) },
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (query.isNotBlank() && query.trim() != activeQuery) {
                                IconButton({
                                    keyboard?.hide()
                                    m.runAbookSearch(query)
                                }) { Icon(Icons.search, "Search audiobooks", Modifier.size(18.dp), p.orangeInk) }
                            }
                            if (query.isNotEmpty() || activeQuery.isNotEmpty()) {
                                IconButton({
                                    keyboard?.hide()
                                    m.clearAbookSearch()
                                }) { Icon(Icons.cross, "Clear search", Modifier.size(18.dp), p.text2) }
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        keyboard?.hide()
                        m.runAbookSearch(query)
                    }),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }

            item("boards") {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal = 16.dp, vertical = 2.dp),
                    Arrangement.spacedBy(8.dp),
                ) {
                    AbookBoard.entries.forEach { b ->
                        Chip(b.label, activeQuery.isEmpty() && b == board, slim = true) {
                            keyboard?.hide()
                            m.clearAbookSearch()
                            m.selectAbookBoard(b, force = false)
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
                        if (!loading) Text("${shown.size}", color = p.text2, style = Type.small)
                    }
                }
            }

            problem?.let { err ->
                item("error") {
                    Column(
                        Modifier.padding(16.dp, 8.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(p.badBg).padding(16.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        Arrangement.spacedBy(10.dp),
                    ) {
                        Text(err, color = p.badText, style = Type.body)
                        Pill("Try again") {
                            if (activeQuery.isNotEmpty()) m.runAbookSearch(activeQuery) else m.selectAbookBoard(board, force = true)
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
                        Pill(if (m.abookBoardLoadingMore) "Loading more…" else "Load more", enabled = !m.abookBoardLoadingMore) {
                            m.loadMoreAbookBoard(board)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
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
                Text(credits, color = p.text2, style = Type.small, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            val meta = buildList {
                if (entry.format.isNotEmpty()) add(entry.format)
                if (showBoard && entry.boardName.isNotEmpty()) add(entry.boardName)
                entry.publishedAt?.let { add(relativeDate(it)) }
            }
            if (meta.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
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
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AudiobookPage(m: DuckModel, initial: AbookEntry, toUsenet: () -> Unit, toServices: () -> Unit) {
    val p = LocalPalette.current
    val context = LocalContext.current
    val largeFont = LocalDensity.current.fontScale >= 1.5f

    var entry by remember(initial.id) { mutableStateOf(m.abookDetails[initial.id] ?: initial) }
    var loadingDetails by remember(initial.id) { mutableStateOf(!entry.detailed) }
    var detailProblem by remember(initial.id) { mutableStateOf<String?>(null) }
    var detailRound by remember(initial.id) { mutableIntStateOf(0) }

    var category by rememberSaveable(initial.id, m.abook?.category) { mutableStateOf(m.abook?.category?.ifEmpty { "audio" } ?: "audio") }
    var confirmResend by remember { mutableStateOf(false) }

    val grab = m.abookGrabs[entry.id] ?: AbookGrabState()
    val sent = grab.result != null
    val knownCats = remember(m.categories, category) {
        (listOf(category, "audio") + m.categories).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    LaunchedEffect(initial.id, detailRound) {
        if (!entry.detailed || detailRound > 0) {
            loadingDetails = true
            detailProblem = null
            try {
                detailProblem = attempt { entry = m.loadAbookDetails(entry) }
            } finally {
                loadingDetails = false
            }
        }
    }

    LaunchedEffect(grab.result) {
        grab.result?.let { msg -> m.notice = Notice(msg) }
    }

    Column(Modifier.fillMaxSize()) {
        PageTop(m, "Audiobook")
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item("hero") {
                val coverBlock: @Composable () -> Unit = {
                    Box(Modifier.size(96.dp).clip(RoundedCornerShape(14.dp))) {
                        Tile("audio", 96.dp, 96.dp)
                        if (entry.coverUrl.isNotEmpty()) {
                            AsyncImage(
                                model = ImageRequest.Builder(context).data(entry.coverUrl).build(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
                val infoBlock: @Composable () -> Unit = {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(entry.title, Modifier.semantics { heading() }, p.text, style = Type.title)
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
                            FlowRow(
                                Modifier.padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                facts.forEach { fact ->
                                    Text(
                                        fact,
                                        Modifier.clip(RoundedCornerShape(6.dp)).background(p.high).padding(horizontal = 7.dp, vertical = 2.dp),
                                        p.text2,
                                        style = Type.small,
                                    )
                                }
                            }
                        }
                    }
                }
                if (largeFont) {
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(p.low).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        coverBlock()
                        infoBlock()
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(p.low).padding(16.dp),
                        Arrangement.spacedBy(14.dp),
                        Alignment.Top,
                    ) {
                        coverBlock()
                        Box(Modifier.weight(1f)) { infoBlock() }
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
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.badBg).padding(14.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        Arrangement.spacedBy(8.dp),
                    ) {
                        Text(msg, color = p.badText, style = Type.small)
                        Pill("Try again") { detailRound++ }
                    }
                }
            }

            item("actions") {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(p.low).padding(16.dp),
                    Arrangement.spacedBy(12.dp),
                ) {
                    if (!m.has(Kind.NZBduck)) {
                        Text("Connect NZBduck in Services to unlock and download audiobooks.", color = p.badText, style = Type.body)
                        Pill("Open Services", Modifier.fillMaxWidth(), main = true, onClick = toServices)
                    } else {
                        Text("NZBduck category", Modifier.semantics { heading() }, p.text, style = Type.section)
                        Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup(), Arrangement.spacedBy(8.dp)) {
                            knownCats.forEach { cat ->
                                Chip(cat, category.equals(cat, ignoreCase = true), slim = true) { category = cat }
                            }
                        }
                        Pill(
                            text = when {
                                grab.running -> "Unlocking & finding NZB…"
                                sent -> "Send again to NZBduck"
                                else -> "Unlock & send to NZBduck"
                            },
                            modifier = Modifier.fillMaxWidth(),
                            main = !sent,
                            enabled = !grab.running,
                        ) {
                            if (sent) confirmResend = true else m.startAudiobookGrab(entry, category)
                        }
                    }

                    if (grab.steps.isNotEmpty()) {
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.high).padding(12.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            Arrangement.spacedBy(8.dp),
                        ) {
                            grab.steps.forEach { st ->
                                val statusLabel = when (st.state) {
                                    GrabState.Running -> "In progress"
                                    GrabState.Done -> "Completed"
                                    GrabState.Missed -> "Not found"
                                    GrabState.Failed -> "Failed"
                                }
                                Row(
                                    Modifier.fillMaxWidth().semantics(mergeDescendants = true) { stateDescription = statusLabel },
                                    Arrangement.spacedBy(10.dp),
                                    Alignment.CenterVertically,
                                ) {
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

                    grab.problem?.let { err ->
                        Text(
                            err,
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.badBg).padding(12.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite },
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

    if (confirmResend) {
        Confirm(
            "Send again to NZBduck?",
            "This audiobook was already sent to NZBduck in this session. Send another copy to \"$category\"?",
            "Send again",
            close = { confirmResend = false },
        ) {
            m.startAudiobookGrab(entry, category)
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
