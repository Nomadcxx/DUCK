package io.github.nomadcxx.duck

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException
import java.time.LocalDate

/** Something waiting to be added: a link, or a file read from another app. */
class Incoming(val link: String = "", val files: List<Taken> = emptyList(), val torrent: Boolean = link.startsWith("magnet:", true) || link.substringBefore('?').endsWith(".torrent", true))

/** A validated deep link waiting to be opened once DUCK is unlocked. */
class PendingLink(val destination: DeepLink)

/** A file another app handed over. */
class Taken(val name: String, val data: ByteArray)

/** A line at the bottom of the screen, with an optional way back. */
class Notice(val text: String, val undo: (() -> Unit)? = null)

/** What NZBduck says about the item whose page is open. */
data class Page(val id: Long, val files: List<JobFile> = emptyList(), val stages: List<Stage> = emptyList())

/** Persistent state for an in-flight or completed audiobook unlock/resolve/send run. */
data class AbookGrabState(
    val steps: List<GrabStep> = emptyList(),
    val running: Boolean = false,
    val result: String? = null,
    val problem: String? = null,
    val queuedOffline: Boolean = false,
)

/** A page on top of the tabs. */
sealed interface Place {
    data class Job(val id: Long) : Place
    data class OfTitle(val kind: Kind, val id: Long) : Place
    data class Releases(val hunt: Hunt) : Place
    class Find(kind: Kind, words: String = "") : Place {
        var kind by mutableStateOf(kind)
        var words by mutableStateOf(words)
        var asked by mutableStateOf(words)
    }
    data class Browse(val name: String, val kind: Kind, val path: String) : Place
    data class Person(val id: Long, val name: String) : Place
    data class Preview(val pick: Pick) : Place
    data class OfTorrent(val hash: String) : Place
    data class OfCollection(val id: Long) : Place
    data class Import(val kind: Kind, val item: ArrQueueItem) : Place
    class Library(section: String = "") : Place { var section by mutableStateOf(section) }
    data object Order : Place
    data object Torrents : Place
    data object Plex : Place
    data class Audiobook(val entry: AbookEntry) : Place
    data class AbookBoardBrowse(val board: AbookBoard?) : Place
    data class AbookTrendingBrowse(val title: String, val topRated: Boolean = false) : Place
    data class AbookPreview(val book: TrendingBook) : Place
}

/** How one connected service is doing. */
data class Link(
    val connection: Connection,
    val route: Route? = null,
    /** Why the last read failed; anything shown is then as it was at [readAt]. */
    val problem: String? = null,
    /** Waiting will not help: the saved key or login has to change. */
    val badKey: Boolean = false,
    val readAt: Long = 0,
)

/** NZBduck's lists. */
data class Live(
    val queue: Queue? = null,
    val history: List<HistoryItem> = emptyList(),
    val historyRead: Boolean = false,
    val warnings: List<Warning> = emptyList(),
    val speeds: List<Long> = emptyList(),
)

/** What a manager is waiting on, and which download belongs to which title. */
data class ArrLive(val queue: List<ArrQueueItem> = emptyList(), val owners: Map<String, Long> = emptyMap(), val health: List<Health> = emptyList())

/** A show or movie on a certain day. */
data class Dated(val day: LocalDate, val place: Place.OfTitle, val title: String, val detail: String, val state: String = "", val bad: Boolean = false, val at: String = "")

/** The Home tab's rows. */
data class HomeLists(val coming: List<Dated> = emptyList(), val added: List<Dated> = emptyList(), val shelves: List<Shelf> = emptyList(), val disks: List<Disk> = emptyList(), val problems: List<String> = emptyList(), val reading: Boolean = false)

private val TMDB_KEY_RE = Regex("[\\w.-]{20,}")
private val VALID_THEMES = setOf("system", "dark", "light")

/** Sanitizes a DISPLAY_NAME supplied by another app before storing or displaying it. */
fun sanitizeSharedName(raw: String?, torrent: Boolean): String {
    val fallback = if (torrent) "shared.torrent" else "shared.nzb"
    val cleaned = raw.orEmpty()
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .replace("..", "")
        .filter { it.code >= 0x20 && it.code != 0x7F }
        .trim()
        .take(180)
    return cleaned.ifEmpty { fallback }
}

/** Validates every field of a decrypted backup before any local state or storage is mutated. */
fun validateBackupData(b: Backup) {
    b.services.forEach { (kind, c) ->
        val home = parseAddress(c.home, requireHttps = false)
        val away = parseAddress(c.away, requireHttps = true)
        if (home == null && away == null) throw AddressProblem("${kind.label} in this backup has no usable address.")
        validateHeaders(c.headers)
        if (!kind.sessions && (c.key.isBlank() || !isValidHeaderValue(c.key))) {
            throw IllegalArgumentException("${kind.label} in this backup has an invalid API key.")
        }
    }
    b.tmdb?.let { key ->
        if (!TMDB_KEY_RE.matches(key.trim())) throw IllegalArgumentException("The TMDB key in this backup is not valid.")
    }
    b.abook?.takeIf { it.configured }?.let { cfg ->
        val endpoint = cfg.endpoint.trim().ifEmpty { "https://abook.link/" }
        val apiKey = cfg.apiKey.trim()
        try {
            AbookClient(endpoint, apiKey)
            if (cfg.hasNzbKing) NzbKingClient(username = cfg.nzbKingUser.trim(), password = cfg.nzbKingPass)
            if (cfg.hasEasyNews) EasyNewsClient(username = cfg.easyNewsUser.trim(), password = cfg.easyNewsPass)
        } catch (e: Refused) {
            throw IllegalArgumentException(e.message ?: "The abook.link settings in this backup are not valid.")
        }
    }
}

class DuckModel(app: Application) : AndroidViewModel(app) {
    private val store = Store(app)
    private val apis = mutableMapOf<Kind, Api>()
    private val ticks = mutableMapOf<Kind, Int>()
    private val pollLocks = Kind.entries.associateWith { Mutex() }
    private var knownIds = emptySet<Long>()

    val links = mutableStateMapOf<Kind, Link>()
    val arr = mutableStateMapOf<Kind, ArrLive>()
    val library = mutableStateMapOf<Kind, List<Title>>()
    val stack = mutableStateListOf<Place>()
    var live by mutableStateOf(Live()); private set
    var torrents by mutableStateOf(emptyList<Torrent>()); private set
    var tasks by mutableStateOf(emptyList<Task>()); private set
    var page by mutableStateOf<Page?>(null); private set
    var categories by mutableStateOf(emptyList<String>()); private set
    var incoming by mutableStateOf<Incoming?>(null)
    var pendingLink by mutableStateOf<PendingLink?>(null)
    var notice by mutableStateOf<Notice?>(null)
    /** Goes up with every change made, so open pages read again. */
    var changes by mutableIntStateOf(0); private set
    private var activeActions by mutableIntStateOf(0)
    val busy get() = activeActions > 0

    /** Elapsed-realtime timestamp when the app last moved to background (survives rotation). */
    var leftAt: Long = 0L

    init {
        Kind.entries.forEach { k ->
            store.load(k)?.let { c ->
                runCatching { Api(c, k) }.getOrNull()?.let { api ->
                    apis[k] = api
                    links[k] = Link(c)
                }
            }
        }
    }

    var tmdb by mutableStateOf(store.tmdb?.takeIf { TMDB_KEY_RE.matches(it) }?.let { Tmdb(it) }); private set
    var abook by mutableStateOf(store.abook); private set
    private var abookClient: AbookClient? = store.abook?.takeIf { it.configured }?.let { runCatching { AbookClient(it.endpoint, it.apiKey) }.getOrNull() }
    private var nzbResolver: NzbResolver? = store.abook?.takeIf { it.configured }?.let { makeResolver(it) }
    val abookReady get() = abook?.configured == true && abookClient != null

    private val abookArtClient = AudiobookArtClient(cacheFile = File(app.cacheDir, "abook_art_v2.json"))
    val abookArt = mutableStateMapOf<String, AbookArt>()
    private var artDiskLoaded = false
    private val artSemaphore = Semaphore(6)
    private val artInFlight = mutableSetOf<String>()

    val abookBoards = mutableStateMapOf<AbookBoard, List<AbookEntry>>()
    val abookCursors = mutableStateMapOf<AbookBoard, String?>()
    val abookDetails = mutableStateMapOf<String, AbookEntry>()
    val abookGrabs = mutableStateMapOf<String, AbookGrabState>()
    private val abookUnlocks = mutableMapOf<String, AbookUnlock>()

    var abookLatest by mutableStateOf<List<AbookEntry>>(emptyList()); private set
    var abookLatestCursor by mutableStateOf<String?>(null); private set
    var abookLatestLoading by mutableStateOf(false); private set
    var abookLatestLoadingMore by mutableStateOf(false); private set
    var abookLatestProblem by mutableStateOf<String?>(null); private set
    var abookTrending by mutableStateOf<List<TrendingBook>>(emptyList()); private set
    var abookTopRated by mutableStateOf<List<TrendingBook>>(emptyList()); private set
    var abookChartsLoading by mutableStateOf(false); private set
    private var booksHomeAt: Long = 0L
    private var booksHomeJob: Job? = null
    private var abookLatestMoreJob: Job? = null

    var abookBoard by mutableStateOf(AbookBoard.SciFi); private set
    var abookBoardLoading by mutableStateOf(false); private set
    var abookBoardLoadingMore by mutableStateOf(false); private set
    var abookBoardProblem by mutableStateOf<String?>(null); private set
    var abookSearchQuery by mutableStateOf(""); private set
    var abookActiveQuery by mutableStateOf(""); private set
    var abookSearchResults by mutableStateOf<List<AbookEntry>>(emptyList()); private set
    var abookSearching by mutableStateOf(false); private set
    var abookSearchProblem by mutableStateOf<String?>(null); private set
    private var abookBoardJob: Job? = null
    private var abookSearchJob: Job? = null

    fun artFor(entry: AbookEntry): AbookArt? = abookArt[artCacheKey(entry)]
    fun coverFor(entry: AbookEntry): String = artFor(entry)?.coverUrl?.ifEmpty { null } ?: entry.coverUrl

    /** Hydrates square covers & Audible ratings in bounded parallel batches without touching abook.link rate limits. */
    fun hydrateAbookArt(entries: List<AbookEntry>, limit: Int = 24) {
        if (entries.isEmpty()) return
        viewModelScope.launch {
            if (!artDiskLoaded) {
                artDiskLoaded = true
                abookArt.putAll(abookArtClient.loadCache())
            }
            entries.take(limit).forEach { entry ->
                val key = artCacheKey(entry)
                if (key in abookArt || !artInFlight.add(key)) return@forEach
                launch {
                    try {
                        val resolved = artSemaphore.withPermit { abookArtClient.resolve(entry) }
                        if (resolved != null) abookArt[key] = resolved
                        else abookArt.putIfAbsent(key, AbookArt(checkedAt = now()))
                    } catch (_: IOException) {
                        // Nobody could be asked, so it is looked up again the next time it is shown.
                    } finally {
                        artInFlight.remove(key)
                    }
                }
            }
        }
    }

    /** Loads the Books discovery dashboard: global latest releases, trending/top-rated charts, and featured board shelves. */
    fun readBooksHome(again: Boolean = false): Job? {
        val client = abookClient ?: return null
        val fresh = !again && booksHomeAt > 0 && now() - booksHomeAt < 3600 && abookLatest.isNotEmpty()
        if (fresh) {
            hydrateAbookArt(abookLatest, limit = 30)
            return null
        }
        booksHomeJob?.cancel()
        abookLatestProblem = null
        abookLatestLoading = true
        abookChartsLoading = true
        var job: Job? = null
        job = viewModelScope.launch {
            if (!artDiskLoaded) {
                artDiskLoaded = true
                abookArt.putAll(abookArtClient.loadCache())
            }
            val chartsJob = launch {
                try {
                    val t = launch {
                        val list = abookArtClient.trending()
                        if (list.isNotEmpty()) abookTrending = list
                    }
                    val r = launch {
                        val list = abookArtClient.topRated()
                        if (list.isNotEmpty()) abookTopRated = list
                    }
                    t.join(); r.join()
                } finally {
                    if (booksHomeJob === job) abookChartsLoading = false
                }
            }
            val feedJob = launch {
                try {
                    val err = attempt {
                        val page = client.latestAll()
                        if (abookClient !== client) return@attempt
                        abookLatest = page.items
                        abookLatestCursor = if (page.items.isEmpty() || page.nextBefore.isNullOrBlank()) null else page.nextBefore
                        booksHomeAt = now()
                        hydrateAbookArt(page.items, limit = 30)
                    }
                    if (booksHomeJob === job) abookLatestProblem = err
                    // Gently top up the primary discovery boards only when the global 50 had few items for them.
                    if (err == null && abookClient === client) {
                        val featured = listOf(AbookBoard.SciFi, AbookBoard.GeneralFiction, AbookBoard.History, AbookBoard.ActionAdventure)
                        for (b in featured) {
                            if (abookClient !== client) break
                            val already = abookBoards[b]?.size ?: abookLatest.count { it.board == b }
                            if (already < 5 && abookBoards[b] == null) {
                                attempt { loadAbookBoard(b, more = false) }
                            }
                        }
                    }
                } finally {
                    if (booksHomeJob === job) abookLatestLoading = false
                }
            }
            chartsJob.join(); feedJob.join()
        }
        booksHomeJob = job
        return job
    }

    fun loadMoreAbookLatest() {
        val client = abookClient ?: return
        val cursor = abookLatestCursor.orEmpty()
        if (abookLatestLoading || abookLatestLoadingMore || cursor.isEmpty()) return
        abookLatestProblem = null
        abookLatestLoadingMore = true
        abookLatestMoreJob?.cancel()
        var job: Job? = null
        job = viewModelScope.launch {
            try {
                val err = attempt {
                    val page = client.latestAll(cursor)
                    if (abookClient !== client) return@attempt
                    val prev = abookLatest
                    val merged = (prev + page.items).distinctBy { it.id }
                    abookLatest = merged
                    val stalled = page.items.isEmpty() || page.nextBefore.isNullOrBlank() ||
                        page.nextBefore == cursor || merged.size == prev.size
                    abookLatestCursor = if (stalled) null else page.nextBefore
                    hydrateAbookArt(page.items, limit = 24)
                }
                if (abookLatestMoreJob === job) abookLatestProblem = err
            } finally {
                if (abookLatestMoreJob === job) abookLatestLoadingMore = false
            }
        }
        abookLatestMoreJob = job
    }

    private fun clearAbookCaches() {
        booksHomeJob?.cancel(); booksHomeJob = null
        abookLatestMoreJob?.cancel(); abookLatestMoreJob = null
        abookBoardJob?.cancel(); abookBoardJob = null
        abookSearchJob?.cancel(); abookSearchJob = null
        abookBoards.clear(); abookCursors.clear(); abookDetails.clear()
        abookGrabs.clear(); abookUnlocks.clear()
        abookLatest = emptyList(); abookLatestCursor = null
        abookLatestLoading = false; abookLatestLoadingMore = false; abookLatestProblem = null
        booksHomeAt = 0L
        abookBoardLoading = false; abookBoardLoadingMore = false; abookBoardProblem = null
        abookSearchQuery = ""; abookActiveQuery = ""; abookSearchResults = emptyList()
        abookSearching = false; abookSearchProblem = null
    }

    private fun makeResolver(c: AbookConfig): NzbResolver {
        val king = if (c.hasNzbKing) runCatching { NzbKingClient(username = c.nzbKingUser.trim(), password = c.nzbKingPass) }.getOrNull() else null
        val easy = if (c.hasEasyNews) runCatching { EasyNewsClient(username = c.easyNewsUser.trim(), password = c.easyNewsPass) }.getOrNull() else null
        return NzbResolver(king = king, easy = easy)
    }

    suspend fun saveAbook(cfg: AbookConfig?): String? {
        if (cfg == null) {
            store.abook = null; abook = null; abookClient = null; nzbResolver = null
            clearAbookCaches()
            return null
        }
        val clean = cfg.copy(
            endpoint = cfg.endpoint.trim().ifEmpty { "https://abook.link/" },
            apiKey = cfg.apiKey.trim(),
            category = cfg.category.trim().ifEmpty { "audio" },
            nzbKingUser = cfg.nzbKingUser.trim(),
            easyNewsUser = cfg.easyNewsUser.trim(),
        )
        // Category-only edits need no remote re-check and preserve loaded boards/details.
        val existing = abook
        if (existing != null && abookClient != null && nzbResolver != null &&
            existing.copy(category = clean.category) == clean
        ) {
            try { store.abook = clean } catch (_: GeneralSecurityException) { return NOT_SEALED } catch (_: ProviderException) { return NOT_SEALED }
            abook = clean
            return null
        }
        val client = try { AbookClient(clean.endpoint, clean.apiKey) } catch (e: Refused) { return e.message }
        attempt { client.check() }?.let { return it }
        val king = if (clean.hasNzbKing) {
            val k = try { NzbKingClient(username = clean.nzbKingUser, password = clean.nzbKingPass) } catch (e: IllegalArgumentException) { return e.message }
            attempt { k.check() }?.let { return it }
            k
        } else null
        val easy = if (clean.hasEasyNews) {
            val e = try { EasyNewsClient(username = clean.easyNewsUser, password = clean.easyNewsPass) } catch (e: IllegalArgumentException) { return e.message }
            attempt { e.check() }?.let { return it }
            e
        } else null
        try { store.abook = clean } catch (_: GeneralSecurityException) { return NOT_SEALED } catch (_: ProviderException) { return NOT_SEALED }
        abook = clean
        abookClient = client
        nzbResolver = NzbResolver(king = king, easy = easy)
        clearAbookCaches()
        return null
    }

    fun selectAbookBoard(board: AbookBoard, force: Boolean = false): Job? {
        abookBoardJob?.cancel()
        abookBoard = board
        abookBoardProblem = null
        abookBoardLoadingMore = false
        if (!force && abookBoards[board] != null) {
            abookBoardLoading = false
            return null
        }
        abookBoardLoading = true
        var job: Job? = null
        job = viewModelScope.launch {
            try {
                val err = attempt { loadAbookBoard(board, more = false) }
                if (abookBoardJob === job) abookBoardProblem = err
            } finally {
                if (abookBoardJob === job) abookBoardLoading = false
            }
        }
        abookBoardJob = job
        return job
    }

    fun loadMoreAbookBoard(board: AbookBoard) {
        if (abookBoardLoading || abookBoardLoadingMore || abookCursors[board].isNullOrEmpty()) return
        abookBoardProblem = null
        abookBoardLoadingMore = true
        var job: Job? = null
        job = viewModelScope.launch {
            try {
                val err = attempt { loadAbookBoard(board, more = true) }
                if (abookBoardJob === job) abookBoardProblem = err
            } finally {
                if (abookBoardJob === job) abookBoardLoadingMore = false
            }
        }
        abookBoardJob = job
    }

    fun updateAbookSearchQuery(query: String) {
        abookSearchQuery = query
        if (query.isBlank() && abookActiveQuery.isNotEmpty()) clearAbookSearch()
    }

    fun runAbookSearch(raw: String = abookSearchQuery): Job? {
        val clean = raw.trim()
        if (clean.isEmpty()) {
            clearAbookSearch()
            return null
        }
        abookSearchJob?.cancel()
        abookSearchQuery = clean
        abookActiveQuery = clean
        abookSearchResults = emptyList()
        abookSearchProblem = null
        abookSearching = true
        val client = abookClient
        var job: Job? = null
        job = viewModelScope.launch {
            try {
                val err = attempt {
                    val found = searchAbooks(clean)
                    if (abookSearchJob === job && abookClient === client && abookActiveQuery == clean) {
                        abookSearchResults = found
                        hydrateAbookArt(found, limit = 30)
                    }
                }
                if (abookSearchJob === job) abookSearchProblem = err
            } finally {
                if (abookSearchJob === job) abookSearching = false
            }
        }
        abookSearchJob = job
        return job
    }

    fun clearAbookSearch() {
        abookSearchJob?.cancel()
        abookSearchJob = null
        abookSearchQuery = ""
        abookActiveQuery = ""
        abookSearchResults = emptyList()
        abookSearchProblem = null
        abookSearching = false
    }

    suspend fun loadAbookBoard(board: AbookBoard, more: Boolean = false): List<AbookEntry> {
        val client = abookClient ?: throw Unreachable("Connect abook.link in Settings first.")
        val cursor = if (more) abookCursors[board].orEmpty() else ""
        val page = client.latest(board, cursor)
        if (abookClient !== client) return abookBoards[board].orEmpty()
        val prev = if (more) abookBoards[board].orEmpty() else emptyList()
        val merged = if (more) (prev + page.items).distinctBy { it.id } else page.items
        abookBoards[board] = merged
        val stalled = page.items.isEmpty() || page.nextBefore.isNullOrBlank() ||
            (more && (page.nextBefore == cursor || merged.size == prev.size))
        abookCursors[board] = if (stalled) null else page.nextBefore
        hydrateAbookArt(page.items, limit = 24)
        return merged
    }

    suspend fun searchAbooks(query: String): List<AbookEntry> =
        (abookClient ?: throw Unreachable("Connect abook.link in Settings first.")).search(query)

    suspend fun loadAbookDetails(entry: AbookEntry): AbookEntry {
        abookDetails[entry.id]?.let { return it }
        val client = abookClient ?: throw Unreachable("Connect abook.link in Settings first.")
        val full = client.details(entry)
        if (abookClient === client) {
            abookDetails[entry.id] = full
            if (full.coverUrl.isNotEmpty()) {
                abookArtClient.rememberDirectCover(full, full.coverUrl)
                val key = artCacheKey(full)
                val cur = abookArt[key]
                if (cur == null || cur.coverUrl.isEmpty()) {
                    abookArt[key] = (cur ?: AbookArt()).copy(coverUrl = full.coverUrl, source = cur?.source?.ifEmpty { "abook.link" } ?: "abook.link", checkedAt = now())
                }
            } else {
                hydrateAbookArt(listOf(full), limit = 1)
            }
        }
        return full
    }

    /** Runs the full unlock -> NZB resolve -> NZBduck send pipeline inside [viewModelScope] so navigating away never cancels it. */
    fun startAudiobookGrab(entry: AbookEntry, category: String) {
        if (abookGrabs[entry.id]?.running == true) return
        val client = abookClient
        val resolver = nzbResolver
        if (client == null || resolver == null) {
            abookGrabs[entry.id] = AbookGrabState(problem = "Connect abook.link in Settings first.")
            return
        }
        val nzbApi = api(Kind.NZBduck)
        if (nzbApi == null) {
            abookGrabs[entry.id] = AbookGrabState(problem = "Connect NZBduck in Settings to download audiobooks.")
            return
        }

        fun update(transform: (AbookGrabState) -> AbookGrabState) {
            abookGrabs[entry.id] = transform(abookGrabs[entry.id] ?: AbookGrabState())
        }

        // The page shows what went wrong by itself, so only say it when the person has moved on.
        fun tellIfAway(problem: String) {
            if ((stack.lastOrNull() as? Place.Audiobook)?.entry?.id != entry.id) notice = Notice("${entry.displayTitle}: $problem")
        }

        fun recordStep(step: GrabStep) {
            update { st ->
                val list = st.steps.toMutableList()
                val idx = list.indexOfFirst { it.key == step.key }
                if (idx >= 0) list[idx] = step else list += step
                st.copy(steps = list)
            }
        }

        abookGrabs[entry.id] = AbookGrabState(running = true)
        viewModelScope.launch {
            var activeStepKey: String? = null
            try {
                val cachedUnlock = abookUnlocks[entry.id]
                val unlocked = if (cachedUnlock != null) {
                    recordStep(GrabStep("unlock", "Unlocked on abook.link (reusing saved unlock)", GrabState.Done))
                    cachedUnlock
                } else {
                    activeStepKey = "unlock"
                    recordStep(GrabStep("unlock", "Unlocking on abook.link…", GrabState.Running))
                    val u = client.unlock(entry.id)
                    if (abookClient === client) abookUnlocks[entry.id] = u
                    activeStepKey = null
                    recordStep(GrabStep("unlock", "Unlocked on abook.link", GrabState.Done))
                    u
                }
                val nzbBytes = resolver.find(unlocked.searchString) { step -> recordStep(step) }
                activeStepKey = "send"
                recordStep(GrabStep("send", "Sending to NZBduck…", GrabState.Running))
                val jobTitle = abookJobName(entry.title, "abooklink-${entry.id}")
                val cat = category.trim().ifEmpty { abook?.category ?: "audio" }
                try {
                    nzbApi.addNzb("$jobTitle.nzb", nzbBytes, jobTitle, unlocked.password, cat, priority = null)
                    activeStepKey = null
                    recordStep(GrabStep("send", "Sent to NZBduck ($cat)", GrabState.Done))
                    ticks[Kind.NZBduck] = 0
                    viewModelScope.launch { poll(Kind.NZBduck) }
                    update { it.copy(running = false, result = "Sent $jobTitle to NZBduck", problem = null, queuedOffline = false) }
                    notice = Notice("Sent $jobTitle to NZBduck")
                } catch (_: NotReached) {
                    // Save unlocked NZB + archive password into encrypted outbox so daily quota is never wasted.
                    val parcel = Parcel(
                        kind = Kind.NZBduck,
                        files = listOf(Taken("$jobTitle.nzb", nzbBytes)),
                        name = jobTitle,
                        password = unlocked.password,
                        category = cat,
                    )
                    val saved = try {
                        sending.withLock {
                            kept += withContext(Dispatchers.IO) { outbox.add(parcel) }
                        }
                        true
                    } catch (_: IOException) {
                        false
                    } catch (_: GeneralSecurityException) {
                        false
                    } catch (_: ProviderException) {
                        false
                    }
                    activeStepKey = null
                    if (saved) {
                        recordStep(GrabStep("send", "NZBduck unreachable — saved offline to send automatically", GrabState.Done))
                        update {
                            it.copy(
                                running = false,
                                result = "Saved $jobTitle offline — DUCK will send it to NZBduck once reachable.",
                                problem = null,
                                queuedOffline = true,
                            )
                        }
                        notice = Notice("NZBduck did not answer. DUCK keeps $jobTitle and sends it later.")
                    } else {
                        recordStep(GrabStep("send", "NZBduck unreachable and could not save offline", GrabState.Failed))
                        update { it.copy(running = false, problem = "NZBduck did not answer, and the phone could not save the NZB offline.") }
                    }
                }
            } catch (e: Refused) {
                val msg = e.message ?: "Request was refused."
                activeStepKey?.let { key -> recordStep(GrabStep(key, msg, GrabState.Failed)) }
                update { st ->
                    st.copy(
                        steps = st.steps.map { if (it.state == GrabState.Running) it.copy(state = GrabState.Failed) else it },
                        running = false,
                        problem = msg,
                    )
                }
                tellIfAway(msg)
            } catch (e: Unreachable) {
                val msg = e.message ?: "Could not reach service."
                activeStepKey?.let { key -> recordStep(GrabStep(key, msg, GrabState.Failed)) }
                update { st ->
                    st.copy(
                        steps = st.steps.map { if (it.state == GrabState.Running) it.copy(state = GrabState.Failed) else it },
                        running = false,
                        problem = msg,
                    )
                }
                tellIfAway(msg)
            }
        }
    }

    /** Checks a TMDB key by using it, and saves it only if that works. Null removes it. */
    suspend fun useTmdb(key: String?): String? {
        val t = key?.trim()?.let { if (!TMDB_KEY_RE.matches(it)) return "That does not look like a TMDB key."; Tmdb(it) }
        if (t != null) attempt { t.check() }?.let { return it }
        try { store.tmdb = key?.trim() } catch (_: GeneralSecurityException) { return NOT_SEALED } catch (_: ProviderException) { return NOT_SEALED }
        tmdb = t
        readHome(again = true)
        return null
    }

    fun api(kind: Kind): Api? = apis[kind]

    /** "system", "dark" or "light". */
    var theme by mutableStateOf(store.theme); private set
    fun useTheme(t: String) { val clean = t.takeIf { it in VALID_THEMES } ?: "system"; store.theme = clean; theme = clean }
    var firstTab by mutableStateOf(store.firstTab); private set
    fun startOn(tab: String) { store.firstTab = tab; firstTab = tab }

    /** Locally archived NZBduck history entries ("id:completedAt"). Never modifies the server. */
    var archived by mutableStateOf(store.archivedHistory); private set
    fun isArchived(item: HistoryItem) = item.archiveKey() in archived
    fun archive(item: HistoryItem, on: Boolean) {
        val key = item.archiveKey()
        archived = if (on) archived + key else archived - key
        store.archivedHistory = archived
        notice = Notice(if (on) "Archived ${item.title}" else "Moved ${item.title} back to History") {
            archived = if (on) archived - key else archived + key
            store.archivedHistory = archived
        }
    }

    /** How much of NZBduck's history to read. */
    var historySize by mutableIntStateOf(100); private set
    fun moreHistory() { historySize += 200; ticks[Kind.NZBduck] = 0; viewModelScope.launch { poll(Kind.NZBduck) } }
    fun clearFailed(list: List<HistoryItem>) {
        val drop = list.map { it.archiveKey() }.toSet()
        act("Cleared ${count(list.size)}") { list.forEach { change("DELETE", "history/${it.id}") } }
        if (drop.any { it in archived }) { archived = archived - drop; store.archivedHistory = archived }
    }
    /** Whether anything is coming in right now. */
    val moving get() = (live.queue?.speed ?: 0) > 0 || torrents.any { it.dlspeed > 0 }
    fun has(kind: Kind) = kind in links

    /** Checks a connection by reading with it, and saves it only if that works. Returns what went wrong. */
    suspend fun connect(kind: Kind, c: Connection): String? {
        try {
            if (parseAddress(c.home, requireHttps = false) == null && parseAddress(c.away, requireHttps = true) == null) {
                return "Enter at least one address."
            }
            validateHeaders(c.headers)
            if (!kind.sessions) {
                if (c.key.isBlank()) return "Enter the API key."
                if (!isValidHeaderValue(c.key)) return "The API key has characters that cannot be sent. Copy it again."
            }
            val candidate = Api(c, kind)
            when (kind) {
                Kind.NZBduck -> candidate.queue()
                Kind.Sonarr, Kind.Radarr -> candidate.arrStatus().appName.let { if (it != kind.label) return "That address is ${it.ifEmpty { "something else" }}, not ${kind.label}." }
                Kind.QBittorrent -> candidate.version()
                Kind.Plex2Jellyfin -> candidate.daemon()
            }
            replace(kind, c)
            apis[kind] = candidate
            links[kind] = Link(c, candidate.route, readAt = now())
            viewModelScope.launch { poll(kind) }
            clearWidgetPosterCache(getApplication())
            refreshWidgets(getApplication())
            return null
        } catch (e: AddressProblem) { return e.message
        } catch (e: Refused) { return e.message
        } catch (e: Unreachable) { return e.message
        } catch (_: GeneralSecurityException) { return NOT_SEALED
        } catch (_: ProviderException) { return NOT_SEALED
        } catch (_: IllegalArgumentException) { return "The API key has characters that cannot be sent. Copy it again." }
    }

    /**
     * Saves a changed connection. What waits to be sent always stays, and what DUCK remembers about the service
     * stays while it is still the same server.
     */
    private fun replace(kind: Kind, c: Connection) {
        val same = links[kind]?.connection?.sameServer(c) == true
        // Saved first, so a phone that cannot seal the key keeps the old connection.
        store.save(kind, c)
        if (!same) store.forgetDetails(kind)
        drop(kind, keepArchive = same)
    }

    /** Disconnects, and lets go of everything kept for the service. */
    fun forget(kind: Kind) {
        store.clear(kind)
        drop(kind, keepArchive = false)
        viewModelScope.launch {
            sending.withLock {
                val gone = kept.filter { it.parcel.kind == kind }
                gone.forEach { k -> withContext(Dispatchers.IO) { outbox.drop(k) } }
                kept.removeAll(gone)
            }
        }
        clearWidgetPosterCache(getApplication())
        refreshWidgets(getApplication())
    }

    /** Clears what was read from a service. */
    private fun drop(kind: Kind, keepArchive: Boolean) {
        apis -= kind; links -= kind; ticks -= kind; arr -= kind; library -= kind
        when (kind) {
            Kind.NZBduck -> { live = Live(); page = null; categories = emptyList(); if (!keepArchive) archived = emptySet() }
            Kind.QBittorrent -> torrents = emptyList()
            Kind.Plex2Jellyfin -> tasks = emptyList()
            else -> {}
        }
    }

    /** The phone just allowed the home network, so look there again. */
    fun homeAllowed() { apis.values.forEach { it.lookAgain() }; readHome(again = true) }

    /** Called again and again while DUCK is on screen, serialized per service so ticks never interleave. */
    suspend fun poll(kind: Kind) = pollLocks.getValue(kind).withLock {
        val api = apis[kind] ?: return@withLock
        try {
            when (kind) {
                Kind.NZBduck -> pollQueue(api)
                Kind.QBittorrent -> pollTorrents(api)
                Kind.Sonarr, Kind.Radarr -> pollArr(api)
                Kind.Plex2Jellyfin -> (api.tasks("flagged").tasks + api.tasks("failed").tasks)
                    .distinctBy { it.id }
                    .let { if (apis[kind] === api) tasks = it }
            }
            if (apis[kind] === api) links[kind]?.let { links[kind] = it.copy(route = api.route, problem = null, badKey = false, readAt = now()) }
            if (apis[kind] === api) flush(api)
        } catch (e: Refused) { failed(api, e.message, e.code == 401)
        } catch (e: Unreachable) { failed(api, e.message) }
    }

    private fun failed(api: Api, why: String?, badKey: Boolean = false) {
        val k = api.kind
        if (apis[k] === api) links[k]?.let { links[k] = it.copy(problem = why ?: "${k.label} did not answer.", badKey = badKey, route = null) }
    }

    private suspend fun pollQueue(api: Api) {
        val tick = ticks[Kind.NZBduck] ?: 0
        val queue = api.queue()
        val ids = queue.items.orEmpty().map { it.id }.toSet()
        // History is longer, so read it when something left the queue and now and then.
        val history = if (!live.historyRead || tick % 10 == 0 || (knownIds - ids).isNotEmpty()) api.history(historySize).items.orEmpty() else live.history
        val warnings = if (tick % 15 == 0) api.warnings().warnings.orEmpty() else live.warnings
        if (categories.isEmpty()) categories = api.categories().categories.orEmpty().map { it.name }
        if (apis[Kind.NZBduck] !== api) return
        knownIds = ids
        ticks[Kind.NZBduck] = tick + 1
        live = Live(queue, history, true, warnings, (live.speeds + queue.speed).takeLast(60))
        page?.let { readPage(it.id) }
    }

    private suspend fun pollTorrents(api: Api) {
        val tick = ticks[Kind.QBittorrent] ?: 0
        val moving = api.torrents("downloading")
        // Broken ones are not among the downloading, and rarely change.
        val broken = if (tick % 10 == 0) api.torrents("errored") else torrents.filter { it.broken }
        if (apis[Kind.QBittorrent] !== api) return
        ticks[Kind.QBittorrent] = tick + 1
        torrents = (broken + moving).distinctBy { it.hash }
    }

    private suspend fun pollArr(api: Api) {
        val tick = ticks[api.kind] ?: 0
        val old = arr[api.kind]
        val queue = api.arrQueue()
        // The grab history and the health checks are long and change slowly: read them now and then, or when the queue moved.
        val slow = old == null || tick % 10 == 0 || queue.map { it.id } != old.queue.map { it.id }
        val grabs = if (slow) api.grabs() else emptyList()
        val owners = old?.owners.orEmpty() + grabs.associate { it.downloadId.lowercase() to (it.movieId ?: it.seriesId ?: 0) } +
            queue.associate { it.downloadId.lowercase() to (it.movieId ?: it.seriesId ?: 0) }
        val health = if (slow) api.health() else old.health
        ticks[api.kind] = tick + 1
        if (apis[api.kind] === api) arr[api.kind] = ArrLive(queue, owners - "", health)
    }

    private val libraryRead = mutableMapOf<Kind, Long>()

    /** Reads every title. That is megabytes, so it is kept for ten minutes unless asked for [again]. Returns what went wrong. */
    suspend fun readLibrary(kind: Kind, again: Boolean = false): String? {
        val api = apis[kind] ?: return null
        if (!again && kind in library && now() - (libraryRead[kind] ?: 0) < 600) return null
        val before = library[kind]
        return attempt { api.titles().let { if (apis[kind] === api && library[kind] === before) { library[kind] = it; libraryRead[kind] = now() } } }
    }

    /** Puts a title that was just read into the library list. */
    fun noted(kind: Kind, t: Title) { library[kind]?.let { l -> if (l.any { it.id == t.id && it != t }) library[kind] = l.map { if (it.id == t.id) t else it } } }

    /** The show or movie a download is for, from the managers' own records. */
    fun ownerOf(download: String): Place.OfTitle? = arr.firstNotNullOfOrNull { (k, a) -> a.owners[download.lowercase()]?.takeIf { it > 0 }?.let { Place.OfTitle(k, it) } }

    var home by mutableStateOf(HomeLists()); private set
    private var homeKey: Any? = null
    private var homeFor: Any? = null
    private var homeGen: Long = 0L
    /** Keeps the rows in one order however they arrive. */
    private val rows = java.util.TreeMap<Int, Shelf>()
    private val disksByKind = mutableMapOf<Kind, List<Disk>>()

    /** Fills the Home tab, each part by itself so one slow source hides nothing. Kept for an hour. */
    fun readHome(again: Boolean = false): Job? {
        val key = listOf(links.mapValues { it.value.connection }, tmdb, LocalDate.now(), System.currentTimeMillis() / 3_600_000)
        if (!again && key == homeKey && (home.reading || home.problems.isEmpty())) return null
        homeKey = key
        val gen = ++homeGen
        val today = LocalDate.now()
        val arrs = listOf(Kind.Sonarr, Kind.Radarr).mapNotNull { apis[it] }
        // A refresh keeps what is shown until its replacement arrives; other services or another source start afresh.
        if (homeFor != key.take(2)) { homeFor = key.take(2); rows.clear(); disksByKind.clear(); home = HomeLists() }
        home = home.copy(problems = emptyList(), reading = true)
        fun part(block: suspend () -> Unit) = viewModelScope.launch {
            attempt(block)?.let { if (homeGen == gen) home = home.copy(problems = (home.problems + it).distinct()) }
        }
        fun put(change: (HomeLists) -> HomeLists) { if (homeGen == gen) home = change(home) }
        fun row(at: Int, s: Shelf) { if (s.picks.isNotEmpty() && homeGen == gen) { rows[at] = s; home = home.copy(shelves = rows.values.toList()) } }
        val t = tmdb
        val jobs = arrs.flatMap { api ->
            fun List<Dated>.others() = filter { it.place.kind != api.kind }
            listOf(
                part { coming(listOf(api), today, today.plusDays(7)).let { new -> put { h -> h.copy(coming = (h.coming.others() + new).sortedBy { it.day }) } } },
                part { api.justAdded().mapNotNull { it.dated(api.kind, today) }.let { new -> put { h -> h.copy(added = (h.added.others() + new).sortedByDescending { it.at }) } } },
                part {
                    api.disks().filter { it.totalSpace > 0 }.let { new ->
                        put { h ->
                            disksByKind[api.kind] = new
                            val merged = disksByKind.values.flatten().distinctBy { it.path }.sortedBy { it.path }
                            h.copy(disks = merged)
                        }
                    }
                },
            )
        } + listOf(
            // Radarr's recommendations come from the library itself, so they stay even when TMDB gives the rest.
            part { apis[Kind.Radarr]?.discover()?.forEachIndexed { n, s -> if (t == null || s.name == RECOMMENDED) row(if (s.name == RECOMMENDED) 25 else n * 10, s) } },
            part { if (t == null) withContext(Dispatchers.Default) { shelves(Maze.week(today), today) }.forEachIndexed { n, s -> row(5 + n * 10, s) } },
            // The libraries are needed to say which ones are already in the library.
            part { arrs.filter { it.kind !in library }.forEach { readLibrary(it.kind) } },
        ) + t?.shelves(today).orEmpty().mapIndexed { n, (name, kind, path) -> part { row(n * 10, Shelf(name, kind, t!!.page(path, kind, 1).first, TMDB, path)) } }
        return viewModelScope.launch { jobs.joinAll(); put { it.copy(reading = false) } }
    }

    private fun Imported.dated(k: Kind, today: LocalDate): Dated? {
        val t = series ?: movie ?: return null
        return Dated(today, Place.OfTitle(k, seriesId + movieId), t.title, episode?.code ?: if (t.year > 0) "${t.year}" else "", at = date)
    }

    /** The library's own copy of a discovered title. */
    fun owned(x: Pick): Title? = library[x.kind]?.find { x.tvdb > 0 && it.tvdbId == x.tvdb || x.tmdb > 0 && it.tmdbId == x.tmdb }

    var adding by mutableStateOf<Found?>(null); private set
    var addProblem by mutableStateOf<String?>(null); private set
    var submitting by mutableStateOf(false); private set

    fun libraryId(f: Found) = f.title.id.takeIf { it > 0 } ?: library[f.kind]
        ?.find { it.externalId(f.kind) == f.title.externalId(f.kind) }?.id

    fun select(f: Found?) {
        if (f != null) libraryId(f)?.let { open(Place.OfTitle(f.kind, it)); return }
        adding = f
        addProblem = null
    }

    fun add(f: Found, profile: Int, folder: String, search: Boolean, more: Extras) {
        if (adding !== f || submitting) return
        val kind = f.kind
        libraryId(f)?.let { select(null); open(Place.OfTitle(kind, it)); return }
        val api = apis[kind] ?: return
        submitting = true
        addProblem = null
        viewModelScope.launch {
            try {
                val problem = attempt {
                    val t = api.addTitle(f, profile, folder, search, more)
                    if (apis[kind] !== api) return@attempt
                    store.remember(kind, profile, folder)
                    library[kind]?.let { titles ->
                        library[kind] = (titles.filterNot { it.id == t.id } + t).sortedBy { it.sortTitle }
                    }
                    changes++
                    if (adding === f) { select(null); open(Place.OfTitle(kind, t.id)) }
                    notice = Notice("Added ${f.title.title} to ${kind.label}")
                    if (kind !in library) readLibrary(kind)
                }
                if (problem != null) {
                    if (adding === f) addProblem = problem else notice = Notice(problem)
                }
            } finally { submitting = false }
        }
    }

    /** What each open page had read, beside [stack]. */
    private val memories = mutableListOf<PageMemory>()
    val memory get() = memories.lastOrNull()
    val memoryIds get() = memories.map { it.id }

    fun open(place: Place) {
        if (stack.lastOrNull() != place) { stack += place; memories += PageMemory() }
        if (place is Place.Job) openJob(place.id)
    }
    fun back() {
        val popped = stack.removeLastOrNull()
        memories.removeLastOrNull()
        val top = stack.lastOrNull()
        if (top is Place.Job) openJob(top.id) else if (popped is Place.Job) page = null
    }
    fun clearStack() { stack.clear(); memories.clear(); page = null }

    private fun openJob(id: Long) {
        page = Page(id)
        viewModelScope.launch { attempt { readPage(id) }?.let { notice = Notice(it) } }
    }

    private suspend fun readPage(id: Long) {
        val api = apis[Kind.NZBduck] ?: return
        val inQueue = live.queue?.items.orEmpty().any { it.id == id }
        val next = if (inQueue) api.files(id).let { Page(id, it.files.orEmpty(), it.stages.orEmpty()) }
        else api.historyDetail(id).let { Page(id, stages = it.attempts.orEmpty().maxByOrNull { a -> a.id }?.stages.orEmpty()) }
        if (page?.id == id) page = next.copy(stages = next.stages.filter { it.stage != "Timing" }) // raw timings are for debugging
    }

    /** Changes something on a service, says so, and reads it again. */
    fun act(kind: Kind, done: String?, undo: (() -> Unit)? = null, after: suspend () -> Unit = {}, block: suspend Api.() -> Unit) {
        val api = apis[kind] ?: return
        viewModelScope.launch {
            activeActions++
            try {
                val problem = attempt { api.block() }
                if (problem != null) notice = Notice(problem) else if (done != null) notice = Notice(done, undo)
                if (problem == null && apis[kind] === api) {
                    ticks[kind] = 0
                    changes++
                    after()
                    poll(kind)
                }
            } finally {
                activeActions = (activeActions - 1).coerceAtLeast(0)
            }
        }
    }
    private fun act(done: String?, undo: (() -> Unit)? = null, block: suspend Api.() -> Unit) = act(Kind.NZBduck, done, undo, block = block)

    private fun leave(job: Long) { if (stack.lastOrNull() == Place.Job(job)) back() }

    fun pauseAll(minutes: Int = 0) = act(if (minutes == 0) "Queue paused" else "Queue paused for ${duration(minutes * 60L)}", ::resumeAll) { change("POST", "queue/pause", body("minutes" to minutes)) }
    fun resumeAll() = act(null) { change("POST", "queue/resume") }
    fun pause(i: QueueItem) = act("Paused ${i.title}", { resume(i) }) { change("POST", "queue/${i.id}/pause") }
    fun resume(i: QueueItem) = act(null) { change("POST", "queue/${i.id}/resume") }
    fun force(i: QueueItem) = act("Trying ${i.title} now") { change("POST", "queue/${i.id}/force") }
    fun toTop(i: QueueItem) = act("Moved ${i.title} to the top") { change("POST", "queue/reorder", body("id" to i.id, "position" to 0)) }
    fun priority(i: QueueItem, p: Int) = act("${i.title} is now ${priorityName(p).lowercase()} priority", { setPriority(i, i.priority) }) { change("POST", "queue/${i.id}/priority", body("priority" to p)) }
    private fun setPriority(i: QueueItem, p: Int) = act(null) { change("POST", "queue/${i.id}/priority", body("priority" to p)) }
    fun category(i: QueueItem, c: String) = act("${i.title} goes to $c") { change("POST", "queue/${i.id}/category", body("category" to c)) }
    fun rename(i: QueueItem, name: String) = act("Renamed") { change("POST", "queue/${i.id}/rename", body("name" to name)) }
    fun unlock(i: QueueItem, password: String) = act("Password sent, unpacking ${i.title}") { change("POST", "queue/${i.id}/password", body("password" to password)) }
    fun discard(i: QueueItem) { leave(i.id); act("Deleted ${i.title}") { change("DELETE", "queue/${i.id}") } }
    fun retry(i: HistoryItem, password: String = "") = act("Trying ${i.title} again") { change("POST", "history/${i.id}/retry", body("password" to password)) }
    fun remove(i: HistoryItem, files: Boolean) {
        leave(i.id)
        if (i.archiveKey() in archived) { archived = archived - i.archiveKey(); store.archivedHistory = archived }
        act("Removed ${i.title}") { change("DELETE", "history/${i.id}" + if (files) "?del_files=1" else "") }
    }
    fun dismiss(w: Warning) = act(null) { change("POST", "warnings/${Uri.encode(w.key)}/dismiss") }

    /** Closes the add screen and shows what else was shared, such as torrents that came along with NZBs. */
    fun nextIncoming() { incoming = waiting.removeFirstOrNull() }
    private val waiting = ArrayDeque<Incoming>()

    fun addNzb(what: Incoming, name: String, password: String, category: String, priority: Int?) {
        nextIncoming()
        send(Parcel(Kind.NZBduck, what.link.trim(), what.files, name.trim(), password, category, priority), if (what.files.size > 1) "Added ${what.files.size} NZBs to NZBduck" else "Added to NZBduck")
    }

    fun addTorrent(what: Incoming, name: String, category: String, tags: Set<String>, paused: Boolean) {
        nextIncoming()
        send(Parcel(Kind.QBittorrent, what.link.trim(), what.files, name.trim(), category = category, tags = tags, paused = paused), if (what.files.size > 1) "Added ${what.files.size} torrents to qBittorrent" else "Added to qBittorrent")
    }

    private val outbox = Outbox(File(app.filesDir, "outbox"), store::seal, store::open)
    /** What waits on the phone until its service answers. */
    val kept = mutableStateListOf<Kept>()
    private val sending = Mutex()
    init {
        viewModelScope.launch {
            sending.withLock {
                val loaded = withContext(Dispatchers.IO) { outbox.all() }
                val existingIds = kept.map { it.id }.toSet()
                kept += loaded.filterNot { it.id in existingIds }
            }
        }
    }

    /** Adds something now, or keeps it for when the service answers. */
    private fun send(p: Parcel, done: String) = act(p.kind, done) {
        try { deliver(p) } catch (e: Undelivered) {
            try {
                sending.withLock { kept += withContext(Dispatchers.IO) { outbox.add(e.rest) } }
            } catch (_: IOException) {
                throw Refused(0, "${p.kind.label} did not answer, and the phone has no room to keep it.")
            } catch (_: GeneralSecurityException) {
                throw Refused(0, "${p.kind.label} did not answer, and the phone could not seal it for later.")
            } catch (_: ProviderException) {
                throw Refused(0, "${p.kind.label} did not answer, and the phone could not seal it for later.")
            }
            val msg = if (e.partialError.isNotEmpty()) e.partialError else "${p.kind.label} did not answer. DUCK keeps it and adds it once it does."
            throw Refused(0, msg)
        }
    }

    /** Sends what was kept for a service that just answered. Anything that goes wrong waits for the person, so nothing is added twice. */
    private suspend fun flush(api: Api) {
        if (kept.none { it.parcel.kind == api.kind && it.why.isEmpty() } || !sending.tryLock()) return
        try {
            for (k in kept.filter { it.parcel.kind == api.kind && it.why.isEmpty() }) {
                var why: String? = null
                try { withContext(Dispatchers.IO) { outbox.sending(k) }; api.deliver(k.parcel) } catch (e: Undelivered) {
                    if (e.rest.files.size == k.parcel.files.size) { withContext(Dispatchers.IO) { outbox.mark(k, "") }; return }
                    // Part of it went, so only the rest is kept.
                    val rest = withContext(Dispatchers.IO) { outbox.add(e.rest) }
                    withContext(Dispatchers.IO) { outbox.drop(k) }; kept -= k; kept += rest
                    if (e.partialError.isNotEmpty()) notice = Notice(e.partialError)
                    return
                } catch (e: Refused) { why = e.message } catch (e: Unreachable) { why = e.message }
                if (why != null) { val now = withContext(Dispatchers.IO) { outbox.mark(k, why) }; val at = kept.indexOf(k); if (at >= 0) kept[at] = now }
                else { withContext(Dispatchers.IO) { outbox.drop(k) }; kept -= k; ticks[api.kind] = 0; changes++; notice = Notice("Added ${k.parcel.title}, which was waiting for ${api.kind.label}") }
            }
        } catch (_: IOException) { notice = Notice("The phone has no room to keep what is waiting.") }
        catch (_: GeneralSecurityException) { notice = Notice("The phone could not update the saved queue.") }
        catch (_: ProviderException) { notice = Notice("The phone could not update the saved queue.") }
        finally { sending.unlock() }
    }

    // Waits for a send that is going on, by id because sending can have replaced it.
    fun discardKept(k: Kept) = viewModelScope.launch { sending.withLock { kept.find { it.id == k.id }?.let { x -> withContext(Dispatchers.IO) { outbox.drop(x) }; kept -= x } } }
    fun sendKept(k: Kept) = viewModelScope.launch {
        val there = sending.withLock { val at = kept.indexOfFirst { it.id == k.id }; if (at >= 0) kept[at] = withContext(Dispatchers.IO) { outbox.mark(kept[at], "") }; at >= 0 }
        if (!there) return@launch
        poll(k.parcel.kind)
        if (kept.any { it.id == k.id && it.why.isEmpty() }) notice = Notice("${k.parcel.kind.label} still does not answer.")
    }

    var hidden by mutableStateOf(store.hidden); private set
    fun showRow(row: String, on: Boolean) { hidden = if (on) hidden - row else hidden + row; store.hidden = hidden }
    var layout by mutableStateOf(store.layout); private set
    fun arrange(value: LayoutPrefs) { layout = value; store.layout = value }
    fun resetHome() {
        hidden = emptySet()
        store.hidden = hidden
        arrange(layout.copy(rows = emptyList(), compact = false))
    }

    var widgets by mutableStateOf(store.widgets); private set
    fun useWidgets(value: WidgetPrefs) {
        widgets = value
        store.widgets = value
        refreshWidgets(getApplication())
    }

    var notify by mutableStateOf(store.notify); private set
    fun useNotify(value: NotifyPrefs) {
        val old = notify
        notify = value
        store.notify = value
        val app = getApplication<Application>()
        if (!value.enabled) {
            store.clearAllAlertSeen()
            syncAlertSchedule(app, store)
            return
        }
        val turnedOn = !old.enabled
        val categoryEnabled = (!old.finished && value.finished) || (!old.failed && value.failed) || (!old.attention && value.attention)
        if (turnedOn) {
            store.clearAllAlertSeen()
            viewModelScope.launch(Dispatchers.IO) { seedAlertBaselines(app) }
        } else if (categoryEnabled) {
            // Seed newly opted-in categories without wiping already-seen alerts for existing categories.
            viewModelScope.launch(Dispatchers.IO) { seedAlertBaselines(app) }
        }
        syncAlertSchedule(app, store)
    }

    var lock by mutableStateOf(store.lock); private set
    var locked by mutableStateOf(store.lock)
    fun useLock(on: Boolean) {
        store.lock = on
        lock = on
        if (on) {
            clearWidgetPosterCache(getApplication())
            cancelAllAlerts(getApplication())
        }
        refreshWidgets(getApplication())
    }

    /** Writes a locked backup where the person chose. */
    fun backup(to: Uri, password: String) = viewModelScope.launch {
        val b = Backup(links.mapValues { it.value.connection }, store.tmdb, theme, firstTab, hidden, layout, widgets, archived, store.abook)
        val ok = withContext(Dispatchers.IO) { runCatching { getApplication<Application>().contentResolver.openOutputStream(to, "wt")!!.use { it.write(b.lock(password)) } }.isSuccess }
        notice = Notice(if (ok) "Backup saved" else "The backup could not be written there.")
    }

    /** Brings back a backup. Services it does not name stay as they are. Notifications stay opt-in on each device. */
    fun restore(from: Uri, password: String) = viewModelScope.launch {
        val b = try {
            withContext(Dispatchers.IO) {
                val raw = getApplication<Application>().contentResolver.openInputStream(from)
                    ?.use { it.readNBytes(MAX_BACKUP_BYTES + 1) } ?: throw IOException()
                if (raw.size > MAX_BACKUP_BYTES) throw IllegalArgumentException("That backup file is too large.")
                openBackup(raw, password).also { validateBackupData(it) }
            }
        } catch (e: IllegalArgumentException) { notice = Notice(e.message ?: "That is not a DUCK backup."); return@launch
        } catch (e: AddressProblem) { notice = Notice(e.message!!); return@launch
        } catch (_: IOException) { notice = Notice("That file could not be read."); return@launch
        } catch (_: SecurityException) { notice = Notice("That file could not be read."); return@launch }

        // Build all validated runtime clients before mutating persisted storage.
        val builtApis = b.services.mapValues { (k, c) -> Api(c, k) }
        val builtTmdb = b.tmdb?.trim()?.let { Tmdb(it) }
        val builtAbook = b.abook?.takeIf { it.configured }?.let { cfg ->
            val clean = cfg.copy(
                endpoint = cfg.endpoint.trim().ifEmpty { "https://abook.link/" },
                apiKey = cfg.apiKey.trim(),
                category = cfg.category.trim().ifEmpty { "audio" },
                nzbKingUser = cfg.nzbKingUser.trim(),
                easyNewsUser = cfg.easyNewsUser.trim(),
            )
            Triple(clean, AbookClient(clean.endpoint, clean.apiKey), makeResolver(clean))
        }

        try {
            b.services.forEach { (k, c) ->
                replace(k, c)
                apis[k] = builtApis.getValue(k)
                links[k] = Link(c)
                viewModelScope.launch { poll(k) }
            }
            if (builtTmdb != null) {
                store.tmdb = b.tmdb.trim()
                tmdb = builtTmdb
            }
            if (builtAbook != null) store.abook = builtAbook.first
        } catch (_: GeneralSecurityException) { notice = Notice(NOT_SEALED); return@launch
        } catch (_: ProviderException) { notice = Notice(NOT_SEALED); return@launch }
        clearWidgetPosterCache(getApplication())
        if (builtAbook != null) {
            val (clean, client, resolver) = builtAbook
            abook = clean
            abookClient = client
            nzbResolver = resolver
            clearAbookCaches()
        }
        useTheme(b.theme); startOn(b.firstTab); store.hidden = b.hidden; hidden = b.hidden
        arrange(b.layout)
        useWidgets(b.widgets)
        if (Kind.NZBduck in b.services || b.archived.isNotEmpty()) {
            archived = b.archived
            store.archivedHistory = archived
        }
        readHome(again = true)
        refreshWidgets(getApplication())
        notice = Notice("Restored ${count(b.services.size)}".replace("item", "service"))
    }

    /** The profile and folder last used for adding to a manager. */
    fun remembered(kind: Kind) = store.remembered(kind)

    /** Reads NZBs and torrents another app handed over. Nothing is sent until the person taps Add. */
    fun receive(uris: List<Uri>) = viewModelScope.launch {
        val nzbs = mutableListOf<Taken>(); val torrents = mutableListOf<Taken>()
        var problem: String? = null
        val capped = uris.take(MAX_SHARED_FILES)
        var missed = (uris.size - capped.size).coerceAtLeast(0)
        if (missed > 0) problem = "At most $MAX_SHARED_FILES files can be shared at once."
        withContext(Dispatchers.IO) {
            var room = MAX_BATCH_BYTES
            for (uri in capped) try {
                val (file, torrent) = take(uri, minOf(room, MAX_SINGLE_FILE))
                room -= file.data.size
                (if (torrent) torrents else nzbs) += file
            } catch (e: IllegalArgumentException) { missed++; problem = e.message ?: "That file could not be read."
            } catch (_: IOException) { missed++; problem = "That file could not be read."
            } catch (_: SecurityException) { missed++; problem = "The other app did not let DUCK read that file." }
        }
        waiting.clear()
        if (nzbs.isNotEmpty()) waiting += Incoming(files = nzbs, torrent = false)
        if (torrents.isNotEmpty()) waiting += Incoming(files = torrents, torrent = true)
        if (waiting.isNotEmpty()) nextIncoming()
        if (missed > 0) notice = Notice(if (uris.size == 1) problem!! else "$missed of ${uris.size} files were left out. $problem")
    }

    private fun take(uri: Uri, room: Int): Pair<Taken, Boolean> {
        // Only content from other apps: a file path could name DUCK's own private files.
        if (uri.scheme != "content") throw IllegalArgumentException("DUCK can only open files shared by another app.")
        val resolver = getApplication<Application>().contentResolver
        val rawName = try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (_: RuntimeException) {
            null
        }
        val data = resolver.openInputStream(uri)?.use { it.readNBytes(room + 1) } ?: throw IOException()
        if (data.size > room) {
            val label = sanitizeSharedName(rawName, torrent = false)
            throw IllegalArgumentException(if (room == MAX_SINGLE_FILE) "$label is too large to be an NZB or a torrent." else "That is too much to add at once.")
        }
        val start = String(data, 0, minOf(data.size, 4096), Charsets.ISO_8859_1)
        // A torrent is a dictionary, which starts with "d" and the length of its first name.
        val torrent = Regex("d\\d+:").matchesAt(start, 0)
        val name = sanitizeSharedName(rawName, torrent)
        if (!torrent && "<nzb" !in start.lowercase()) throw IllegalArgumentException("$name is not an NZB or a torrent.")
        return Taken(name, data) to torrent
    }

    fun categorise(t: Torrent, category: String, isNew: Boolean) = act(Kind.QBittorrent, if (category.isEmpty()) "Removed the category" else "Moved ${t.title} to $category") {
        if (isNew) form("torrents/createCategory", "category" to category, "savePath" to "")
        torrent("setCategory", t, "category" to category)
    }

    fun tag(t: Torrent, tags: Set<String>) = act(Kind.QBittorrent, "Changed the tags of ${t.title}") {
        val add = tags - t.tagged; val drop = t.tagged - tags
        if (add.isNotEmpty()) torrent("addTags", t, "tags" to add.joinToString(","))
        if (drop.isNotEmpty()) torrent("removeTags", t, "tags" to drop.joinToString(","))
    }

    private fun now() = System.currentTimeMillis() / 1000

    private companion object {
        const val MAX_BACKUP_BYTES = 1 shl 20
        const val MAX_SHARED_FILES = 25
        const val MAX_SINGLE_FILE = 16 shl 20
        const val MAX_BATCH_BYTES = 32 shl 20
    }
}

private const val TMDB = "Lists and pictures from TMDB. DUCK uses the TMDB API but is not endorsed or certified by TMDB. Streaming services from JustWatch."

private const val NOT_SEALED = "The phone could not lock this away safely. Try again in a moment."

/** Runs something and returns why it failed, or null when it worked. */
suspend fun attempt(block: suspend () -> Unit): String? = try { block(); null } catch (e: Refused) { e.message } catch (e: Unreachable) { e.message }

/** The id Sonarr and Radarr know an NZBduck job by. */
fun nzbDownload(id: Long) = "SABnzbd_nzo_$id"

/** Stable local archive marker for a history entry. */
fun HistoryItem.archiveKey() = "$id:$completedAt"

/** Filters NZBduck history by active vs archived, failure/category chip and search words. */
fun filterHistory(all: List<HistoryItem>, archived: Set<String>, filter: String, query: String): List<HistoryItem> {
    val words = query.trim()
    val pool = if (filter == "Archived") all.filter { it.archiveKey() in archived } else all.filter { it.archiveKey() !in archived }
    return pool.filter { words.isEmpty() || it.name.replace('.', ' ').contains(words, true) || it.name.contains(words, true) }
        .filter { filter == "All" || filter == "Archived" || filter == "Failed" && it.failed || it.category == filter }
}

val QueueItem.title get() = ReleaseName.parse(name).title
val HistoryItem.title get() = ReleaseName.parse(name).title
fun priorityName(p: Int) = when { p > 0 -> "High"; p < 0 -> "Low"; else -> "Normal" }
