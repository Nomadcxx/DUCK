package io.github.nomadcxx.duck

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private val BOOK_CARD_WIDE = 114.dp
private val FEATURED_BOARDS = listOf(
    AbookBoard.SciFi,
    AbookBoard.GeneralFiction,
    AbookBoard.History,
    AbookBoard.ActionAdventure,
)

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

// ---- Home -> Books Discovery Dashboard (matching Home -> Movies & Shows)

/** Audiobooks discovery dashboard with hero carousel, Trending/Audible charts, and cover-art shelves. */
@Composable
fun AudiobooksFeed(m: DuckModel) {
    val p = LocalPalette.current
    val keyboard = LocalSoftwareKeyboardController.current
    val cardWidth = if (m.layout.compact) 90.dp else BOOK_CARD_WIDE

    val query = m.abookSearchQuery
    val activeQuery = m.abookActiveQuery

    LaunchedEffect(m.abookReady) {
        if (m.abookReady) m.readBooksHome()
    }

    // Active search switches into a full adaptive square-cover grid (matching Movies/TV search & browse).
    if (activeQuery.isNotEmpty()) {
        val results = m.abookSearchResults
        val loading = m.abookSearching
        val problem = m.abookSearchProblem
        Pull({ m.runAbookSearch(activeQuery)?.join() }) {
            LazyVerticalGrid(
                GridCells.Adaptive(108.dp),
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item("search", { GridItemSpan(maxLineSpan) }) {
                    BooksSearchBar(m, query, activeQuery, keyboard)
                }
                item("searchHeader", { GridItemSpan(maxLineSpan) }) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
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
                        if (!loading) Text("${results.size}", color = p.text2, style = Type.small)
                    }
                }
                problem?.let { err ->
                    item("error", { GridItemSpan(maxLineSpan) }) {
                        BooksErrorBanner(err) { m.runAbookSearch(activeQuery) }
                    }
                }
                if (loading && results.isEmpty()) {
                    item("loading", { GridItemSpan(maxLineSpan) }) {
                        Box(Modifier.fillMaxWidth().padding(48.dp), Alignment.Center) {
                            CircularProgressIndicator(color = p.orange)
                        }
                    }
                } else if (!loading && problem == null && results.isEmpty()) {
                    item("empty", { GridItemSpan(maxLineSpan) }) {
                        Empty("No matching audiobooks", "Try a shorter title or author name.")
                    }
                } else {
                    items(results, key = { it.id }) { entry ->
                        BoxWithConstraints {
                            BookCoverCard(m, entry, maxWidth, showBoard = true) {
                                m.open(Place.Audiobook(entry))
                            }
                        }
                    }
                }
            }
        }
        return
    }

    val latest = m.abookLatest
    val trending = m.abookTrending
    val topRated = m.abookTopRated
    // Keep hero banner order stable while covers hydrate in parallel so cards never jump.
    val heroEntries = remember(latest) { latest.take(6) }

    Pull({ m.readBooksHome(again = true)?.join() }) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item("search") {
                Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    BooksSearchBar(m, query, activeQuery, keyboard)
                }
            }

            if (heroEntries.isNotEmpty()) {
                item("stage") {
                    Box(Modifier.padding(top = 4.dp, bottom = 6.dp)) {
                        BookStage(m, heroEntries)
                    }
                }
            } else if (trending.isNotEmpty()) {
                item("trendingStage") {
                    Box(Modifier.padding(top = 4.dp, bottom = 6.dp)) {
                        TrendingBookStage(m, trending.take(6))
                    }
                }
            }

            item("boards") {
                Section("Boards")
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    Arrangement.spacedBy(8.dp),
                ) {
                    AbookBoard.entries.forEach { b ->
                        Chip(b.label, on = false, slim = true, role = Role.Button) {
                            keyboard?.hide()
                            m.open(Place.AbookBoardBrowse(b))
                        }
                    }
                }
            }

            m.abookLatestProblem?.let { err ->
                item("error") {
                    Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        BooksErrorBanner(err) { m.readBooksHome(again = true) }
                    }
                }
            }

            if (trending.isNotEmpty()) {
                item("trending") {
                    ShelfHeader("Trending now") {
                        m.open(Place.AbookTrendingBrowse("Trending now", topRated = false))
                    }
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(trending.take(15), key = { it.id }) { book ->
                            TrendingBookCard(book, cardWidth) { m.open(Place.AbookPreview(book)) }
                        }
                    }
                }
            }

            if (latest.isNotEmpty()) {
                item("latest") {
                    ShelfHeader("Just dropped") {
                        m.open(Place.AbookBoardBrowse(null))
                    }
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(latest.take(15), key = { it.id }) { entry ->
                            BookCoverCard(m, entry, cardWidth, showBoard = true) {
                                m.open(Place.Audiobook(entry))
                            }
                        }
                    }
                }
            }

            if (topRated.isNotEmpty()) {
                item("topRated") {
                    ShelfHeader("Top rated on Audible") {
                        m.open(Place.AbookTrendingBrowse("Top rated on Audible", topRated = true))
                    }
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(topRated.take(15), key = { it.id }) { book ->
                            TrendingBookCard(book, cardWidth) { m.open(Place.AbookPreview(book)) }
                        }
                    }
                }
            }

            FEATURED_BOARDS.forEach { board ->
                val boardItems = m.abookBoards[board]?.ifEmpty { null } ?: latest.filter { it.board == board }
                if (boardItems.isNotEmpty()) {
                    item("board:${board.name}") {
                        LaunchedEffect(boardItems.size) { m.hydrateAbookArt(boardItems, limit = 15) }
                        ShelfHeader(board.label) {
                            m.open(Place.AbookBoardBrowse(board))
                        }
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(boardItems.take(15), key = { it.id }) { entry ->
                                BookCoverCard(m, entry, cardWidth, showBoard = false) {
                                    m.open(Place.Audiobook(entry))
                                }
                            }
                        }
                    }
                }
            }

            if ((m.abookLatestLoading || m.abookChartsLoading) && latest.isEmpty() && trending.isEmpty()) {
                item("loading") {
                    Box(Modifier.fillMaxWidth().padding(48.dp), Alignment.Center) {
                        CircularProgressIndicator(color = p.orange)
                    }
                }
            }

            if (latest.isNotEmpty() || trending.isNotEmpty() || topRated.isNotEmpty()) {
                item("credit") {
                    Text(
                        "Releases from abook.link. Covers and charts from Audible, Apple Books and Open Library.",
                        Modifier.padding(20.dp, 18.dp),
                        p.text2,
                        style = Type.small,
                    )
                }
            }
        }
    }
}

@Composable
private fun BooksSearchBar(
    m: DuckModel,
    query: String,
    activeQuery: String,
    keyboard: androidx.compose.ui.platform.SoftwareKeyboardController?,
) {
    val p = LocalPalette.current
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
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun BooksErrorBanner(err: String, onRetry: () -> Unit) {
    val p = LocalPalette.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(p.badBg).padding(16.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        Arrangement.spacedBy(10.dp),
    ) {
        Text(err, color = p.badText, style = Type.body)
        Pill("Try again", onClick = onRetry)
    }
}

/** A row's name, which opens all of it. */
@Composable
fun ShelfHeader(title: String, onShowAll: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp)
            .clickable(onClickLabel = "Show all", role = Role.Button, onClick = onShowAll)
            .heightIn(min = 48.dp)
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f).semantics { heading() }, p.text, style = Type.section)
        Text("Show all", color = p.text2, style = Type.small)
    }
}

/** Hero banner carousel for fresh abook.link releases, mirroring Home -> Movies & Shows' Stage. */
@Composable
private fun BookStage(m: DuckModel, entries: List<AbookEntry>) {
    val pages = rememberPagerState { entries.size }
    Lights(entries.getOrNull(pages.currentPage)?.let { m.coverFor(it) }.orEmpty())
    val wide = LocalWindowInfo.current.containerDpSize.width >= 600.dp
    HorizontalPager(
        pages,
        contentPadding = PaddingValues(horizontal = 16.dp),
        pageSpacing = 10.dp,
        pageSize = if (wide) PageSize.Fixed(340.dp) else PageSize.Fill,
    ) { idx ->
        val entry = entries[idx]
        val art = m.artFor(entry)
        val cover = m.coverFor(entry)
        val badge = entry.boardName.ifEmpty { "Just dropped" }
        val facts = buildList {
            if (art != null && art.rating > 0.0) add("★ ${formatRating(art.rating)}")
            if (entry.format.isNotEmpty()) add(entry.format)
            val dur = entry.duration.ifEmpty { art?.duration.orEmpty() }
            if (dur.isNotEmpty()) add(dur)
            else entry.publishedAt?.let { add(relativeDate(it)) }
        }.joinToString(" · ")
        HeroBookBanner(
            coverUrl = cover,
            cacheKey = "abhero:${artCacheKey(entry)}:$cover",
            badge = badge,
            title = entry.displayTitle,
            subtitle = entry.author.ifEmpty { entry.narrator },
            facts = facts,
            pageIndex = idx,
            pageCount = entries.size,
        ) { m.open(Place.Audiobook(entry)) }
    }
}

@Composable
private fun TrendingBookStage(m: DuckModel, books: List<TrendingBook>) {
    val pages = rememberPagerState { books.size }
    Lights(books.getOrNull(pages.currentPage)?.coverUrl.orEmpty())
    val wide = LocalWindowInfo.current.containerDpSize.width >= 600.dp
    HorizontalPager(
        pages,
        contentPadding = PaddingValues(horizontal = 16.dp),
        pageSpacing = 10.dp,
        pageSize = if (wide) PageSize.Fixed(340.dp) else PageSize.Fill,
    ) { idx ->
        val book = books[idx]
        val facts = buildList {
            if (book.rating > 0.0) add("★ ${formatRating(book.rating)}")
            if (book.genre.isNotEmpty()) add(book.genre)
            if (book.year > 0) add("${book.year}")
        }.joinToString(" · ")
        HeroBookBanner(
            coverUrl = book.coverUrl,
            cacheKey = "abthero:${book.id}",
            badge = "Trending audiobook",
            title = book.title,
            subtitle = book.author,
            facts = facts,
            pageIndex = idx,
            pageCount = books.size,
        ) { m.open(Place.AbookPreview(book)) }
    }
}

@Composable
private fun HeroBookBanner(
    coverUrl: String,
    cacheKey: String,
    badge: String,
    title: String,
    subtitle: String,
    facts: String,
    pageIndex: Int,
    pageCount: Int,
    onClick: () -> Unit,
) {
    Box(
        Modifier.fillMaxWidth().heightIn(min = 172.dp).clip(RoundedCornerShape(24.dp))
            .background(Color(0xFF181C24))
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        // Soft dimmed backdrop behind the crisp square artwork so square covers never crop awkwardly.
        if (coverUrl.isNotEmpty()) {
            Poster(coverUrl, null, "${cacheKey}_bg", "audio", Modifier.matchParentSize())
        }
        Box(
            Modifier.matchParentSize().background(
                Brush.horizontalGradient(
                    0f to Color(0xDB111318),
                    0.45f to Color(0xEB111318),
                    1f to Color(0xF5111318),
                ),
            ),
        )
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            Arrangement.spacedBy(14.dp),
            Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(104.dp).clip(RoundedCornerShape(14.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(14.dp)),
            ) {
                Poster(coverUrl, null, cacheKey, "audio", Modifier.fillMaxSize())
            }
            Column(Modifier.weight(1f), Arrangement.spacedBy(5.dp)) {
                Row(
                    Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0xD9111318))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    Arrangement.spacedBy(5.dp),
                    Alignment.CenterVertically,
                ) {
                    Icon(Icons.audio, null, Modifier.size(14.dp), Obsidian.orange)
                    Text(badge, color = Color.White, style = Type.tab, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(title, color = Color(0xFFF1F4F9), style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotEmpty()) {
                    Text(subtitle, color = Color(0xFFD0D7E5), style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(facts, Modifier.weight(1f), Color(0xFFA9B4C9), style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (pageCount > 1) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            repeat(pageCount) { i ->
                                Box(
                                    Modifier.size(if (i == pageIndex) 14.dp else 5.dp, 5.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(if (i == pageIndex) Obsidian.orange else Color.White.copy(alpha = 0.55f)),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Square 1:1 audiobook cover card for shelves and grids (mirroring Movies/TV PickCard). */
@Composable
private fun BookCoverCard(
    m: DuckModel,
    entry: AbookEntry,
    width: Dp,
    showBoard: Boolean,
    onClick: () -> Unit,
) {
    val p = LocalPalette.current
    val art = m.artFor(entry)
    val cover = m.coverFor(entry)
    LaunchedEffect(entry.id) { if (m.artFor(entry) == null) m.hydrateAbookArt(listOf(entry), limit = 1) }
    val badgeText = when {
        art != null && art.rating > 0.0 -> "★ ${formatRating(art.rating)}"
        entry.format.isNotEmpty() -> entry.format
        else -> ""
    }
    val sub = buildList {
        if (entry.author.isNotEmpty()) add(entry.author)
        else if (showBoard && entry.boardName.isNotEmpty()) add(entry.boardName)
        else entry.publishedAt?.let { add(relativeDate(it)) }
    }.joinToString(" · ")

    Column(Modifier.width(width).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick)) {
        Box(Modifier.size(width).clip(RoundedCornerShape(12.dp)).background(p.high)) {
            Poster(cover, null, "abcov:${artCacheKey(entry)}:$cover", "audio", Modifier.fillMaxSize())
            if (badgeText.isNotEmpty()) {
                Text(
                    badgeText,
                    Modifier.align(Alignment.TopEnd).padding(6.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(Color(0xD9111318))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    Color.White,
                    style = Type.tab,
                    maxLines = 1,
                )
            }
        }
        Text(
            entry.displayTitle,
            Modifier.padding(start = 3.dp, top = 6.dp),
            p.text,
            style = Type.tab,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (sub.isNotEmpty()) {
            Text(
                sub,
                Modifier.padding(start = 3.dp, bottom = 3.dp),
                p.text2,
                style = Type.small,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TrendingBookCard(book: TrendingBook, width: Dp, onClick: () -> Unit) {
    val p = LocalPalette.current
    val badgeText = when {
        book.rating > 0.0 -> "★ ${formatRating(book.rating)}"
        book.year > 0 -> "${book.year}"
        else -> ""
    }
    Column(Modifier.width(width).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick)) {
        Box(Modifier.size(width).clip(RoundedCornerShape(12.dp)).background(p.high)) {
            Poster(book.coverUrl, null, "abtr:${book.id}", "audio", Modifier.fillMaxSize())
            if (badgeText.isNotEmpty()) {
                Text(
                    badgeText,
                    Modifier.align(Alignment.TopEnd).padding(6.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(Color(0xD9111318))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    Color.White,
                    style = Type.tab,
                    maxLines = 1,
                )
            }
        }
        Text(
            book.title,
            Modifier.padding(start = 3.dp, top = 6.dp),
            p.text,
            style = Type.tab,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (book.author.isNotEmpty()) {
            Text(
                book.author,
                Modifier.padding(start = 3.dp, bottom = 3.dp),
                p.text2,
                style = Type.small,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ---- Full-Grid Browse Pages (matching BrowsePage on Movies & TV)

/** Full adaptive cover-art grid for either "Just dropped" ([board] == null) or one abook.link board. */
@Composable
fun AbookBoardBrowsePage(m: DuckModel, board: AbookBoard?) {
    val p = LocalPalette.current
    val title = board?.label ?: "Just dropped"
    val items = if (board == null) m.abookLatest else m.abookBoards[board].orEmpty()
    val loading = if (board == null) m.abookLatestLoading else (m.abookBoard == board && m.abookBoardLoading)
    val loadingMore = if (board == null) m.abookLatestLoadingMore else (m.abookBoard == board && m.abookBoardLoadingMore)
    val problem = if (board == null) m.abookLatestProblem else if (m.abookBoard == board) m.abookBoardProblem else null
    val canLoadMore = if (board == null) !m.abookLatestCursor.isNullOrEmpty() else !m.abookCursors[board].isNullOrEmpty()

    LaunchedEffect(board) {
        if (board == null) {
            if (m.abookLatest.isEmpty()) m.readBooksHome() else m.hydrateAbookArt(m.abookLatest, limit = 30)
        } else {
            val cached = m.abookBoards[board]
            if (cached == null) m.selectAbookBoard(board, force = true)
            else m.hydrateAbookArt(cached, limit = 30)
        }
    }

    Column(Modifier.fillMaxSize()) {
        PageTop(m, title)
        Pull({
            if (board == null) m.readBooksHome(again = true)?.join()
            else m.selectAbookBoard(board, force = true)?.join()
        }) {
            LazyVerticalGrid(
                GridCells.Adaptive(108.dp),
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp, 6.dp, 16.dp, 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                problem?.let { err ->
                    item("err", { GridItemSpan(maxLineSpan) }) {
                        BooksErrorBanner(err) {
                            if (board == null) m.readBooksHome(again = true) else m.selectAbookBoard(board, force = true)
                        }
                    }
                }
                if (loading && items.isEmpty()) {
                    item("load", { GridItemSpan(maxLineSpan) }) {
                        Box(Modifier.fillMaxWidth().padding(48.dp), Alignment.Center) {
                            CircularProgressIndicator(color = p.orange)
                        }
                    }
                } else if (!loading && problem == null && items.isEmpty()) {
                    item("empty", { GridItemSpan(maxLineSpan) }) {
                        Empty("No releases here", "Pull down to check abook.link again.")
                    }
                } else {
                    items(items, key = { it.id }) { entry ->
                        BoxWithConstraints {
                            BookCoverCard(m, entry, maxWidth, showBoard = board == null) {
                                m.open(Place.Audiobook(entry))
                            }
                        }
                    }
                }
                if (canLoadMore) {
                    item("more", { GridItemSpan(maxLineSpan) }) {
                        Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), Alignment.Center) {
                            Pill(if (loadingMore) "Loading more…" else "Load more", enabled = !loadingMore) {
                                if (board == null) m.loadMoreAbookLatest() else m.loadMoreAbookBoard(board)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Full adaptive cover-art grid for Trending or Top Rated audiobook charts. */
@Composable
fun AbookTrendingBrowsePage(m: DuckModel, title: String, topRated: Boolean) {
    val books = if (topRated) m.abookTopRated else m.abookTrending
    Column(Modifier.fillMaxSize()) {
        PageTop(m, title)
        if (books.isEmpty()) {
            Empty("Nothing here right now", "Pull down on Books to refresh charts.")
        } else {
            LazyVerticalGrid(
                GridCells.Adaptive(108.dp),
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp, 6.dp, 16.dp, 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(books, key = { it.id }) { book ->
                    BoxWithConstraints {
                        TrendingBookCard(book, maxWidth) { m.open(Place.AbookPreview(book)) }
                    }
                }
            }
        }
    }
}

// ---- Trending Audiobook Preview -> Live abook.link Lookup (mirroring Movies/TV PreviewPage)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AudiobookPreviewPage(m: DuckModel, book: TrendingBook) {
    val p = LocalPalette.current
    val largeFont = LocalDensity.current.fontScale >= 1.5f
    var titleOnly by rememberSaveable(book.id) { mutableStateOf(false) }

    val cleanTitle = remember(book.title) { cleanBookTitleForLookup(book.title) }
    val authorSurname = remember(book.author) { book.author.trim().substringAfterLast(' ').takeIf { it.length > 2 }.orEmpty() }
    val searchTerm = if (titleOnly || authorSurname.isEmpty()) cleanTitle else "$cleanTitle $authorSurname"

    val read = load(book.id, searchTerm) {
        if (!m.abookReady) emptyList() else m.searchAbooks(searchTerm)
    }

    Behind(book.coverUrl, null, "abprev:${book.id}") {
        PageTop(m, "Audiobook")
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item("hero") {
                val coverBlock: @Composable () -> Unit = {
                    Box(Modifier.size(116.dp).clip(RoundedCornerShape(16.dp)).background(p.high)) {
                        Poster(book.coverUrl, null, "abtr:${book.id}", "audio", Modifier.fillMaxSize())
                    }
                }
                val infoBlock: @Composable () -> Unit = {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(book.title, Modifier.semantics { heading() }, p.text, style = Type.heading)
                        if (book.author.isNotEmpty()) Text(book.author, color = p.text2, style = Type.body)
                        if (book.narrator.isNotEmpty()) Text("Narrated by ${book.narrator}", color = p.text2, style = Type.small)
                        val facts = buildList {
                            if (book.rating > 0.0) add("★ ${formatRating(book.rating)}")
                            if (book.duration.isNotEmpty()) add(book.duration)
                            if (book.genre.isNotEmpty()) add(book.genre)
                            if (book.year > 0) add("${book.year}")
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
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(p.low.copy(alpha = 0.92f)).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        coverBlock()
                        infoBlock()
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(p.low.copy(alpha = 0.92f)).padding(16.dp),
                        Arrangement.spacedBy(14.dp),
                        Alignment.Top,
                    ) {
                        coverBlock()
                        Box(Modifier.weight(1f)) { infoBlock() }
                    }
                }
            }

            item("matchesHeader") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Releases on abook.link", Modifier.weight(1f).semantics { heading() }, p.text, style = Type.section)
                    if (!titleOnly && authorSurname.isNotEmpty()) {
                        TextButton({ titleOnly = true }) { Text("Title only", color = p.orangeInk) }
                    }
                }
            }

            val matches = read.value
            if (matches == null) {
                item("waiting") { Waiting(read, "Checking abook.link for \"$searchTerm\"") }
            } else if (matches.isEmpty()) {
                item("none") {
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(p.low).padding(18.dp),
                        Arrangement.spacedBy(10.dp),
                    ) {
                        Text("No matching release found for \"$searchTerm\".", color = p.text2, style = Type.body)
                        if (!titleOnly && authorSurname.isNotEmpty()) {
                            Pill("Search title only", Modifier.fillMaxWidth(), main = true) { titleOnly = true }
                        }
                        Pill("Search in Books", Modifier.fillMaxWidth()) {
                            m.clearStack()
                            m.runAbookSearch(cleanTitle)
                        }
                    }
                }
            } else {
                items(matches, key = { it.id }) { entry ->
                    val enriched = if (entry.coverUrl.isEmpty() && book.coverUrl.isNotEmpty()) entry.copy(coverUrl = book.coverUrl) else entry
                    AudiobookMatchRow(enriched) { m.open(Place.Audiobook(enriched)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudiobookMatchRow(entry: AbookEntry, onOpen: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(p.low)
            .clickable(onClickLabel = "Open release", role = Role.Button, onClick = onOpen)
            .padding(14.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Box(Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)).background(p.high)) {
            Poster(entry.coverUrl, null, "abm:${entry.id}:${entry.coverUrl}", "audio", Modifier.fillMaxSize())
        }
        Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
            Text(entry.displayTitle, color = p.text, style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val credits = listOfNotNull(
                entry.author.ifEmpty { null },
                entry.narrator.ifEmpty { null }?.let { "Narrated by $it" },
            ).joinToString(" · ")
            if (credits.isNotEmpty()) {
                Text(credits, color = p.text2, style = Type.small, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            val meta = buildList {
                if (entry.format.isNotEmpty()) add(entry.format)
                if (entry.duration.isNotEmpty()) add(entry.duration)
                if (entry.boardName.isNotEmpty()) add(entry.boardName)
                entry.publishedAt?.let { add(relativeDate(it)) }
            }
            if (meta.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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

// ---- Detail Page with Blurred Cover Backdrop & Live Unlock -> NZBduck Flow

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

    val art = m.artFor(entry)
    val coverUrl = m.coverFor(entry)
    val narrator = entry.narrator.ifEmpty { art?.narrator.orEmpty() }
    val durationText = entry.duration.ifEmpty { art?.duration.orEmpty() }

    val grab = m.abookGrabs[entry.id] ?: AbookGrabState()
    val sent = grab.result != null
    val knownCats = remember(m.categories, category) {
        (listOf(category, "audio") + m.categories).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    LaunchedEffect(initial.id, detailRound) {
        if (m.coverFor(entry).isEmpty()) m.hydrateAbookArt(listOf(entry), limit = 1)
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

    Behind(coverUrl, null, "abdet:${entry.id}:$coverUrl") {
        PageTop(m, "Audiobook")
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item("hero") {
                val coverBlock: @Composable () -> Unit = {
                    Box(Modifier.size(112.dp).clip(RoundedCornerShape(16.dp)).background(p.high)) {
                        Poster(coverUrl, null, "abcov:${artCacheKey(entry)}:$coverUrl", "audio", Modifier.fillMaxSize())
                    }
                }
                val infoBlock: @Composable () -> Unit = {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(entry.displayTitle, Modifier.semantics { heading() }, p.text, style = Type.title)
                        if (entry.series.isNotEmpty()) Text(entry.series, color = p.orangeInk, style = Type.small)
                        if (entry.author.isNotEmpty()) Text(entry.author, color = p.text2, style = Type.body)
                        if (narrator.isNotEmpty()) Text("Narrated by $narrator", color = p.text2, style = Type.small)
                        val facts = buildList {
                            if (art != null && art.rating > 0.0) add("★ ${formatRating(art.rating)}")
                            if (entry.format.isNotEmpty()) add(entry.format)
                            if (durationText.isNotEmpty()) add(durationText)
                            if (entry.sizeBytes > 0) add(size(entry.sizeBytes))
                            if (entry.year > 0) add("${entry.year}")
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
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(p.low.copy(alpha = 0.92f)).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        coverBlock()
                        infoBlock()
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(p.low.copy(alpha = 0.92f)).padding(16.dp),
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
                        Text("Connect NZBduck in Settings to unlock and download audiobooks.", color = p.badText, style = Type.body)
                        Pill("Open Settings", Modifier.fillMaxWidth(), main = true, onClick = toServices)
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

private fun formatRating(r: Double): String = String.format(Locale.US, "%.1f", r)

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
