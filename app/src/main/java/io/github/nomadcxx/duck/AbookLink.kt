package io.github.nomadcxx.duck

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.ext.DeclHandler
import org.xml.sax.ext.LexicalHandler
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.StringReader
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.xml.XMLConstants
import javax.xml.parsers.SAXParserFactory

/** Saved abook.link + NZB index credentials. Stored encrypted via Android Keystore and .duckbackup. */
@Serializable
data class AbookConfig(
    val endpoint: String = "https://abook.link/",
    val apiKey: String = "",
    val category: String = "audio",
    val nzbKingUser: String = "",
    val nzbKingPass: String = "",
    val easyNewsUser: String = "",
    val easyNewsPass: String = "",
) {
    val configured get() = isValidAbookApiKey(apiKey)
    val hasNzbKing get() = nzbKingUser.isNotBlank() && nzbKingPass.isNotBlank()
    val hasEasyNews get() = easyNewsUser.isNotBlank() && easyNewsPass.isNotBlank()
    override fun toString() = "AbookConfig(configured=$configured, category=$category)"
}

fun isValidAbookApiKey(key: String): Boolean =
    key.startsWith("abook_") && key.length > "abook_".length && key.all { it in '!'..'~' }

/** Major abook.link release boards, matching Yorkie's curated slugs. */
enum class AbookBoard(val label: String, val slug: String) {
    SciFi("Sci-Fi", "science-fiction-7"),
    GeneralFiction("Fiction", "general-fiction-13"),
    History("History", "history-34"),
    ActionAdventure("Action & Adventure", "action-adventure-43"),
    Lecture("Lectures", "the-great-courses-education-27"),
    Science("Science", "nature-science-29"),
    PostApocalyptic("Post-Apocalyptic", "steampunk-dystopian-post-apocalyptic-42"),
    Political("Politics", "current-affairs-politics-33"),
    Philosophy("Philosophy", "philosophy-36"),
    ;

    companion object {
        private val bySlug = entries.associateBy { it.slug }
        fun fromSlug(slug: String?): AbookBoard? = slug?.let { bySlug[it] }
    }
}

/** One audiobook release from abook.link. */
data class AbookEntry(
    val id: String,
    val title: String,
    val cleanTitle: String = "",
    val author: String = "",
    val narrator: String = "",
    val format: String = "",
    val duration: String = "",
    val year: Int = 0,
    val series: String = "",
    val sizeBytes: Long = 0,
    val description: String = "",
    val coverUrl: String = "",
    val sourceUrl: String = "",
    val board: AbookBoard? = null,
    val boardName: String = "",
    val publishedAt: Instant? = null,
    val detailed: Boolean = false,
) {
    /** Clean book title for card UI and cover lookup; falls back to the thread subject. */
    val displayTitle get() = cleanTitle.ifEmpty { title }
}

data class AbookPage(val items: List<AbookEntry>, val nextBefore: String? = null)

data class AbookUnlock(
    val discussionId: String,
    val postId: String,
    val searchString: String,
    val password: String,
    val thanked: Boolean,
) {
    override fun toString() = "AbookUnlock(discussionId=$discussionId, thanked=$thanked)"
}

enum class GrabState { Running, Done, Missed, Failed }

data class GrabStep(val key: String, val text: String, val state: GrabState)

// ---- abook.link Developer API (/api/abook/v1/)

private val VALID_ABOOK_ID = Regex("^[1-9][0-9]{0,11}$")
private const val ABOOK_UNLOCK_RETRY = "abook.link may have recorded the thanks; confirming again is safe."
private const val ABOOK_API_LIMIT = 2L shl 20

@Serializable private data class AbookErrEnv(val error: AbookErrBody? = null)
@Serializable private data class AbookErrBody(val code: String = "")
@Serializable private data class AbookBoardDto(val slug: String = "", val name: String = "")
@Serializable private data class AbookBookDto(
    val title: String? = null,
    val author: String? = null,
    val narrator: String? = null,
    val format: String? = null,
    val duration: String? = null,
    val year: JsonPrimitive? = null,
    val series: String? = null,
    val seriesNumber: JsonPrimitive? = null,
)
@Serializable private data class AbookDetailsDto(val narrator: String? = null, val format: String? = null, val duration: String? = null, val sizeBytes: Long? = null, val description: String? = null, val coverUrl: String? = null)
@Serializable private data class AbookItemDto(val id: String = "", val url: String = "", val subject: String = "", val createdAt: String? = null, val board: AbookBoardDto? = null, val book: AbookBookDto = AbookBookDto(), val details: AbookDetailsDto? = null)
@Serializable private data class AbookBooksDto(val items: List<AbookItemDto> = emptyList(), val nextBefore: String? = null)
@Serializable private data class AbookBookRespDto(val item: AbookItemDto = AbookItemDto())
@Serializable private data class AbookCapsDto(val scopes: List<String> = emptyList())
@Serializable private data class AbookUnlockDto(val discussionId: String = "", val postId: String = "", val searchString: String = "", val password: String? = null, val thanked: Boolean = false)

/** Native client for the abook.link Flarum developer API (/api/abook/v1/). */
class AbookClient(
    endpoint: String,
    private val apiKey: String,
    private val paceMillis: Long = 1100L,
) {
    private val origin: HttpUrl
    private val baseUrl: String
    private val gate = Mutex()
    private var lastRequestAt = 0L

    // Derived from SharedHttp.base (redirects off, remote cleartext blocked, shared pool).
    private val http = SharedHttp.base.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    // Single-shot non-retrying client for POST /unlock (matching Api.once).
    private val once = SharedHttp.base.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .connectionPool(SharedHttp.oncePool)
        .addNetworkInterceptor { chain ->
            val r = chain.proceed(chain.request())
            if (r.code == 503) r.newBuilder().removeHeader("Retry-After").build() else r
        }
        .build()

    init {
        if (!apiKey.startsWith("abook_") || apiKey.length <= "abook_".length) {
            throw Refused(400, "abook.link API key must start with abook_")
        }
        if (!apiKey.all { it in '!'..'~' }) {
            throw Refused(400, "abook.link API key contains invalid characters. Copy it again.")
        }
        val clean = endpoint.trim()
        val parsed = clean.toHttpUrlOrNull()
        if (parsed == null || (parsed.scheme != "http" && parsed.scheme != "https") ||
            parsed.host.isEmpty() || parsed.username.isNotEmpty() || parsed.password.isNotEmpty() ||
            parsed.encodedQuery != null || '#' in clean
        ) {
            throw Refused(400, "Invalid abook.link address.")
        }
        if (!parsed.isHttps && !isHomeHost(parsed.host)) {
            throw Refused(400, "Use https:// for ${parsed.host}. Plain http would expose your abook.link API key.")
        }
        origin = HttpUrl.Builder().scheme(parsed.scheme).host(parsed.host).apply {
            val defaultPort = if (parsed.scheme == "https") 443 else 80
            if (parsed.port != defaultPort) port(parsed.port)
        }.build()
        baseUrl = origin.toString().trimEnd('/') + "/api/abook/v1/"
    }

    /** Verifies which scopes the configured key holds. */
    suspend fun capabilities(): Pair<Boolean, Boolean> {
        val resp = getJson<AbookCapsDto>("capabilities")
        return ("catalogue:read" in resp.scopes) to ("releases:unlock" in resp.scopes)
    }

    /** Verifies the configured developer key can both browse/search and unlock releases. */
    suspend fun check() {
        val (search, unlock) = capabilities()
        if (!search) throw Refused(403, "abook.link key cannot search the catalogue.")
        if (!unlock) throw Refused(403, "abook.link key can search but cannot unlock; make a \"Look up and unlock\" key.")
    }

    /** Reads one page (up to 50 items) of latest releases across all boards. */
    suspend fun latestAll(before: String = ""): AbookPage {
        val q = buildString {
            append("books?limit=50")
            if (before.isNotBlank()) append("&before=").append(urlEncode(before.trim()))
        }
        val resp = getJson<AbookBooksDto>(q)
        return AbookPage(
            items = mapItems(resp.items, null),
            nextBefore = resp.nextBefore?.trim()?.ifEmpty { null },
        )
    }

    /** Reads one page (up to 50 items) of latest releases from a board. */
    suspend fun latest(board: AbookBoard, before: String = ""): AbookPage {
        val q = buildString {
            append("books?board=").append(urlEncode(board.slug)).append("&limit=50")
            if (before.isNotBlank()) append("&before=").append(urlEncode(before.trim()))
        }
        val resp = getJson<AbookBooksDto>(q)
        return AbookPage(
            items = mapItems(resp.items, board),
            nextBefore = resp.nextBefore?.trim()?.ifEmpty { null },
        )
    }

    /** Searches the abook.link catalogue across boards (trimmed to 120 chars like Yorkie). */
    suspend fun search(query: String): List<AbookEntry> {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || trimmed.toByteArray().size > 512) {
            throw Refused(400, "Enter between 1 and 512 characters to search.")
        }
        val q = "books?limit=50&q=${urlEncode(trimCodePoints(trimmed, 120))}"
        val resp = getJson<AbookBooksDto>(q)
        return mapItems(resp.items, null)
    }

    /** Loads full metadata (cover, narrator, format, duration, size, description) for a release. */
    suspend fun details(entry: AbookEntry): AbookEntry {
        if (!VALID_ABOOK_ID.matches(entry.id)) throw Refused(400, "Invalid abook.link discussion ID.")
        val resp = getJson<AbookBookRespDto>("books/${entry.id}")
        val item = resp.item
        if (item.id.isNotEmpty() && item.id != entry.id) {
            throw Unreachable("abook.link returned details for a different release.")
        }
        val id = entry.id
        val detail = item.details
        val board = AbookBoard.fromSlug(item.board?.slug) ?: entry.board
        val seriesLabel = formatSeries(item.book.series, item.book.seriesNumber)
        return entry.copy(
            id = id,
            title = cleanText(item.subject, 300).ifEmpty { entry.title },
            cleanTitle = cleanText(item.book.title.orEmpty(), 240).ifEmpty { entry.cleanTitle },
            author = cleanText(item.book.author.orEmpty(), 200).ifEmpty { entry.author },
            narrator = cleanText(detail?.narrator.orEmpty(), 200).ifEmpty { cleanText(item.book.narrator.orEmpty(), 200) }.ifEmpty { entry.narrator },
            format = cleanText(detail?.format.orEmpty().uppercase(), 50).ifEmpty { cleanText(item.book.format.orEmpty().uppercase(), 50) }.ifEmpty { entry.format },
            duration = cleanText(detail?.duration.orEmpty(), 80).ifEmpty { cleanText(item.book.duration.orEmpty(), 80) }.ifEmpty { entry.duration },
            year = item.book.year?.contentOrNull?.toIntOrNull()?.takeIf { it in 1800..2100 } ?: entry.year,
            series = seriesLabel.ifEmpty { entry.series },
            sizeBytes = detail?.sizeBytes?.takeIf { it > 0 } ?: entry.sizeBytes,
            description = cleanText(detail?.description.orEmpty(), 8000).ifEmpty { entry.description },
            coverUrl = safeCoverUrl(detail?.coverUrl.orEmpty()).ifEmpty { entry.coverUrl },
            sourceUrl = safeSourceUrl(item.url, id),
            board = board,
            boardName = cleanText(item.board?.name.orEmpty(), 80).ifEmpty { board?.label ?: entry.boardName },
            publishedAt = parseIsoInstant(item.createdAt) ?: entry.publishedAt,
            detailed = true,
        )
    }

    /** Unlocks (and thanks if needed) a release, returning its Usenet search string and archive password. */
    suspend fun unlock(id: String): AbookUnlock {
        if (!VALID_ABOOK_ID.matches(id)) throw Refused(400, "Invalid abook.link discussion ID.")
        val (code, text, retryAfter) = pacedCall(once, "POST", "books/$id/unlock")
        if (code !in 200..299) throw mapError(code, text, retryAfter, forUnlock = true)
        val out = try {
            json.decodeFromString<AbookUnlockDto>(text)
        } catch (_: SerializationException) {
            throw Unreachable(ABOOK_UNLOCK_RETRY)
        }
        val search = out.searchString.trim()
        if (search.isEmpty()) throw Unreachable(ABOOK_UNLOCK_RETRY)
        return AbookUnlock(
            discussionId = out.discussionId.ifEmpty { id },
            postId = out.postId,
            searchString = search,
            password = out.password?.trim().orEmpty(),
            thanked = out.thanked,
        )
    }

    private suspend inline fun <reified T> getJson(path: String): T {
        val (code, text, retryAfter) = pacedCall(http, "GET", path)
        if (code !in 200..299) throw mapError(code, text, retryAfter, forUnlock = false)
        return withContext(Dispatchers.Default) {
            try {
                json.decodeFromString<T>(text)
            } catch (_: SerializationException) {
                throw Unreachable("abook.link returned an unexpected reply.")
            }
        }
    }

    private data class RawReply(val code: Int, val body: String, val retryAfter: String?)

    private suspend fun pacedCall(client: OkHttpClient, method: String, path: String): RawReply = gate.withLock {
        if (paceMillis > 0L) {
            val now = System.nanoTime() / 1_000_000L
            val wait = paceMillis - (now - lastRequestAt)
            if (lastRequestAt > 0L && wait > 0L) delay(wait)
            lastRequestAt = System.nanoTime() / 1_000_000L
        }
        val req = Request.Builder()
            .url(baseUrl + path)
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .header("User-Agent", "DUCK")
            .apply { if (method == "POST") post(okhttp3.RequestBody.EMPTY) else get() }
            .build()
        try {
            val r = client.newCall(req).awaitResponse()
            withContext(Dispatchers.IO) {
                r.use { resp ->
                    val bytes = readBoundedBytes(resp.body.byteStream(), ABOOK_API_LIMIT)
                    RawReply(resp.code, String(bytes, StandardCharsets.UTF_8), resp.header("Retry-After"))
                }
            }
        } catch (_: IOException) {
            if (method == "POST") throw Unreachable(ABOOK_UNLOCK_RETRY)
            throw Unreachable("abook.link did not answer.")
        }
    }

    private fun mapItems(items: List<AbookItemDto>, fallbackBoard: AbookBoard?): List<AbookEntry> {
        val seen = HashSet<String>(items.size)
        return items.mapNotNull { item ->
            if (!VALID_ABOOK_ID.matches(item.id) || !seen.add(item.id)) return@mapNotNull null
            val title = cleanText(item.subject, 300)
            if (title.isEmpty()) return@mapNotNull null
            val board = AbookBoard.fromSlug(item.board?.slug) ?: fallbackBoard
            AbookEntry(
                id = item.id,
                title = title,
                cleanTitle = cleanText(item.book.title.orEmpty(), 240),
                author = cleanText(item.book.author.orEmpty(), 200),
                narrator = cleanText(item.book.narrator.orEmpty(), 200),
                format = cleanText(item.book.format.orEmpty().uppercase(), 50),
                duration = cleanText(item.book.duration.orEmpty(), 80),
                year = item.book.year?.contentOrNull?.toIntOrNull()?.takeIf { it in 1800..2100 } ?: 0,
                series = formatSeries(item.book.series, item.book.seriesNumber),
                sourceUrl = safeSourceUrl(item.url, item.id),
                board = board,
                boardName = cleanText(item.board?.name.orEmpty(), 80).ifEmpty { board?.label.orEmpty() },
                publishedAt = parseIsoInstant(item.createdAt),
            )
        }
    }

    private fun formatSeries(series: String?, num: JsonPrimitive?): String {
        val name = cleanText(series.orEmpty(), 120)
        if (name.isEmpty()) return ""
        val n = cleanText(num?.contentOrNull.orEmpty(), 20)
        return if (n.isNotEmpty()) "$name #$n" else name
    }

    private fun safeSourceUrl(raw: String, id: String): String {
        val fallback = "${origin.toString().trimEnd('/')}/d/$id"
        val clean = raw.trim()
        if (clean.isEmpty()) return fallback
        val parsed = clean.toHttpUrlOrNull() ?: return fallback
        if (parsed.scheme != origin.scheme || !parsed.host.equals(origin.host, ignoreCase = true) ||
            parsed.port != origin.port || parsed.username.isNotEmpty() || parsed.password.isNotEmpty()
        ) return fallback
        return parsed.newBuilder().fragment(null).build().toString()
    }

    private fun mapError(status: Int, body: String, retryAfter: String?, forUnlock: Boolean): Exception {
        val code = runCatching { json.decodeFromString<AbookErrEnv>(body).error?.code?.trim().orEmpty() }.getOrDefault("")
        val wait = formatRetryAfter(retryAfter)
        return when {
            code == "invalid_key" || code == "authentication_required" || status == 401 ->
                Refused(401, "abook.link key is invalid, expired or revoked.")
            code == "insufficient_scope" ->
                Refused(403, if (forUnlock) "abook.link key cannot unlock; make a \"Look up and unlock\" key." else "abook.link key cannot search the catalogue.")
            code == "access_unavailable" ->
                Refused(403, "abook.link has turned off API access for this account.")
            code == "thanks_forbidden" ->
                Refused(403, "abook.link does not let this account thank this release.")
            code == "not_found" || status == 404 ->
                Refused(404, "abook.link release not found.")
            code == "no_release" ->
                Refused(422, "This abook.link thread has no release to unlock.")
            code == "unlock_limit" ->
                Refused(429, if (wait.isNotEmpty()) "abook.link daily unlock limit reached; try again in $wait." else "abook.link daily unlock limit reached.")
            code == "rate_limited" || status == 429 ->
                Refused(429, if (wait.isNotEmpty()) "abook.link rate limit reached; try again in $wait." else "abook.link rate limit reached.")
            status in 300..399 ->
                Refused(status, "That abook.link address redirects elsewhere; use https://abook.link/ directly.")
            status in 500..599 ->
                Unreachable(if (forUnlock) ABOOK_UNLOCK_RETRY else "abook.link answered with error $status.")
            else -> Refused(status, "abook.link refused the request.")
        }
    }
}

// ---- Native NZB Resolver Chain (NZBKing -> NZBIndex -> EasyNews -> Binsearch)

const val NZB_LIMIT = 32L shl 20
private const val SEARCH_LIMIT = 2L shl 20
private const val EASYNEWS_LIMIT = 16L shl 20

private val UUID_REGEX = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$", RegexOption.IGNORE_CASE)
private val KING_ID_REGEX = Regex("^[0-9a-f]{24}$", RegexOption.IGNORE_CASE)
private val KING_PARTS_REGEX = Regex("parts:\\s*(\\d+)\\s*/\\s*(\\d+)", RegexOption.IGNORE_CASE)
private val XML_ENC_REGEX = Regex("""^<\?xml[^>]*\sencoding\s*=\s*["']([A-Za-z0-9._-]+)["']""")
private val ALLOWED_PREDEFINED_ENTITIES = setOf("amp", "lt", "gt", "quot", "apos")

internal sealed class IndexMiss(val reason: String, val missed: Boolean = false) : Exception(reason) {
    class NoMatch : IndexMiss("no match", missed = true)
    class Several : IndexMiss("several matches", missed = true)
    class Unrecognised : IndexMiss("page not recognised")
    class Unusable : IndexMiss("unusable NZB")
    class Unauthorized : IndexMiss("login refused")
    class TimedOut : IndexMiss("timed out")
    class Unavailable : IndexMiss("unavailable")
}

/** Simple per-origin in-memory cookie jar for NZBKing session reuse. */
private class MemoryCookieJar : CookieJar {
    private val lock = Any()
    private val store = LinkedHashMap<String, Cookie>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = synchronized(lock) {
        val now = System.currentTimeMillis()
        for (c in cookies) {
            val k = "${c.domain}|${c.path}|${c.name}"
            if (c.expiresAt <= now) store.remove(k) else store[k] = c
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(lock) {
        val now = System.currentTimeMillis()
        store.entries.removeIf { it.value.expiresAt <= now }
        store.values.filter { it.matches(url) }
    }
}

/** Looks up releases on NZBKing using a free account session. */
class NzbKingClient(
    origin: String = "https://www.nzbking.com",
    private val username: String,
    private val password: String,
) {
    private val base = origin.trimEnd('/')
    private val loginMutex = Mutex()
    private val http = SharedHttp.base.newBuilder()
        .cookieJar(MemoryCookieJar())
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    init {
        require(username.isNotBlank() && password.isNotBlank()) { "NZBKing requires a username and password." }
    }

    /** Verifies NZBKing login credentials. */
    suspend fun check() = loginMutex.withLock {
        try {
            signIn()
        } catch (_: IndexMiss.Unauthorized) {
            throw Refused(401, "NZBKing did not accept the login.")
        } catch (_: IndexMiss.Unrecognised) {
            throw Unreachable("NZBKing returned an unexpected reply.")
        } catch (_: IndexMiss) {
            throw Unreachable("NZBKing is temporarily unavailable.")
        }
    }

    internal suspend fun find(code: String): ByteArray {
        val html = search(code)
        val ids = parseKingResults(html, code)
        val id = only(ids)
        return downloadNzb(http, "$base/nzb:$id/")
    }

    private suspend fun search(code: String): String = loginMutex.withLock {
        val quoted = "\"${code.replace("\"", " ")}\""
        val ref = "$base/search/?q=${urlEncode(quoted)}"
        var page = fetchText(http, ref, SEARCH_LIMIT)
        if (isSignedOut(page)) {
            signIn()
            page = fetchText(http, ref, SEARCH_LIMIT)
            if (isSignedOut(page)) throw IndexMiss.Unauthorized()
        }
        if ("did not match any documents" in page) throw IndexMiss.NoMatch()
        if (!hasCssClass(page, "search-results")) throw IndexMiss.Unrecognised()
        page
    }

    private fun isSignedOut(html: String): Boolean =
        Regex("""<a\b[^>]*href\s*=\s*['"]/signin\.html['"]""", RegexOption.IGNORE_CASE).containsMatchIn(html)

    @Serializable private data class KingLoginReply(val status: Int? = null)

    private suspend fun signIn() {
        val page = fetchText(http, "$base/signin.html", SEARCH_LIMIT)
        val token = extractCsrfToken(page) ?: throw IndexMiss.Unrecognised()
        val form = FormBody.Builder()
            .add("user", username)
            .add("current-password", password)
            .add("currenturl", "")
            .add("csrfmiddlewaretoken", token)
            .build()
        val req = Request.Builder()
            .url("$base/signin/")
            .header("Origin", base)
            .header("Referer", "$base/signin.html")
            .header("User-Agent", "DUCK")
            .post(form)
            .build()
        val body = try {
            val r = http.newCall(req).awaitResponse()
            withContext(Dispatchers.IO) {
                r.use { resp ->
                    if (resp.code == 401 || resp.code == 403) throw IndexMiss.Unauthorized()
                    if (resp.code !in 200..299) throw IndexMiss.Unavailable()
                    String(readBoundedBytes(resp.body.byteStream(), 1L shl 20), StandardCharsets.UTF_8)
                }
            }
        } catch (e: IndexMiss) {
            throw e
        } catch (_: SocketTimeoutException) {
            throw IndexMiss.TimedOut()
        } catch (_: IOException) {
            throw IndexMiss.Unavailable()
        }
        val reply = runCatching { json.decodeFromString<KingLoginReply>(body) }.getOrNull()
        val status = reply?.status ?: throw IndexMiss.Unrecognised()
        when (status) {
            0, 1 -> Unit
            3 -> throw IndexMiss.Unavailable()
            else -> throw IndexMiss.Unauthorized()
        }
    }
}

/** Looks up releases on EasyNews using HTTP Basic Auth. */
class EasyNewsClient(
    origin: String = "https://members.easynews.com",
    private val username: String,
    private val password: String,
) {
    private val base = origin.trimEnd('/')
    private val auth = Credentials.basic(username, password, StandardCharsets.UTF_8)
    private val http = SharedHttp.base.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    init {
        require(username.isNotBlank() && password.isNotBlank()) { "EasyNews requires a username and password." }
    }

    suspend fun check() {
        try {
            search("audiobook", 1)
        } catch (_: IndexMiss.Unauthorized) {
            throw Refused(401, "EasyNews did not accept the login.")
        } catch (_: IndexMiss.Unrecognised) {
            throw Unreachable("EasyNews returned an unexpected reply.")
        } catch (_: IndexMiss) {
            throw Unreachable("EasyNews is temporarily unavailable.")
        }
    }

    internal suspend fun find(code: String): ByteArray {
        val rows = search(code, 1000)
        val sets = groupEasySets(rows)
        if (sets.isEmpty()) throw IndexMiss.NoMatch()
        for (set in sets) {
            if (set.any { rowHoldsCode(it, code) }) {
                return downloadEasyNzb(set)
            }
        }
        val data = downloadEasyNzb(sets.first())
        if (nzbSubjects(data).any { containsToken(it, code) }) return data
        throw IndexMiss.NoMatch()
    }

    @Serializable private data class EasyPage(val data: List<JsonObject>? = null)

    private suspend fun search(text: String, rows: Int): List<JsonObject> {
        val ref = "$base/2.0/search/solr-search/?fly=2&pby=$rows&pno=1&sS=0&st=adv&safeO=0&sb=1&s1=dtime&s1d=-&s2=nsubject&s2d=%2B&s3=nrfile&s3d=%2B&gps=${urlEncode(text)}"
        val raw = send("GET", ref, null, EASYNEWS_LIMIT)
        val page = runCatching { json.decodeFromString<EasyPage>(String(raw, StandardCharsets.UTF_8)) }.getOrNull()
        return page?.data ?: throw IndexMiss.Unrecognised()
    }

    private suspend fun downloadEasyNzb(set: List<JsonObject>): ByteArray {
        val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("autoNZB", "1")
        set.forEachIndexed { idx, row ->
            val id = row.str("0")
            val sig = row.str("sig")
            if (id.isEmpty() || sig.isEmpty() || '|' in id || id.any { it.isISOControl() } || sig.any { it.isISOControl() }) {
                throw IndexMiss.Unrecognised()
            }
            val nameB64 = Base64.getEncoder().withoutPadding().encodeToString(row.str("10").toByteArray(StandardCharsets.UTF_8))
            val extB64 = Base64.getEncoder().withoutPadding().encodeToString(row.str("11").toByteArray(StandardCharsets.UTF_8))
            form.addFormDataPart("$idx&sig=$sig", "$id|$nameB64:$extB64")
        }
        val data = send("POST", "$base/2.0/api/dl-nzb", form.build(), NZB_LIMIT)
        return validateAndNormalizeNzb(data)
    }

    private suspend fun send(method: String, url: String, body: okhttp3.RequestBody?, limit: Long): ByteArray {
        val req = Request.Builder()
            .url(url)
            .header("Authorization", auth)
            .header("User-Agent", "DUCK")
            .method(method, body)
            .build()
        return try {
            val r = http.newCall(req).awaitResponse()
            withContext(Dispatchers.IO) {
                r.use { resp ->
                    if (resp.code == 401 || resp.code == 403) throw IndexMiss.Unauthorized()
                    if (resp.code !in 200..299) throw IndexMiss.Unavailable()
                    readBoundedBytes(resp.body.byteStream(), limit)
                }
            }
        } catch (e: IndexMiss) {
            throw e
        } catch (_: SocketTimeoutException) {
            throw IndexMiss.TimedOut()
        } catch (_: IOException) {
            throw IndexMiss.Unavailable()
        }
    }

    private fun JsonObject.str(key: String): String = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()

    private fun rowHoldsCode(row: JsonObject, code: String): Boolean =
        row.values.any { el -> (el as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.let { containsToken(it, code) } == true }

    private fun groupEasySets(rows: List<JsonObject>): List<List<JsonObject>> {
        val grouped = LinkedHashMap<String, MutableList<JsonObject>>()
        for (row in rows) {
            val setId = row.str("19")
            if (setId.isEmpty() || row.str("11").equals(".nzb", ignoreCase = true)) continue
            grouped.getOrPut(setId) { mutableListOf() }.add(row)
        }
        return grouped.values.toList()
    }
}

/** Resolves an abook.link search code into validated UTF-8 NZB bytes via NZBKing -> NZBIndex -> EasyNews -> Binsearch. */
class NzbResolver(
    private val nzbIndexOrigin: String = "https://nzbindex.com",
    private val binsearchOrigin: String = "https://binsearch.info",
    private val king: NzbKingClient? = null,
    private val easy: EasyNewsClient? = null,
) {
    private val http = SharedHttp.base.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    @Serializable private data class NzbIndexResp(val data: NzbIndexData? = null, val error: Boolean = false)
    @Serializable private data class NzbIndexData(val content: List<NzbIndexItem> = emptyList())
    @Serializable private data class NzbIndexItem(val id: String = "", val name: String = "", val complete: Boolean = false)

    suspend fun find(rawCode: String, onStep: (GrabStep) -> Unit = {}): ByteArray {
        val code = rawCode.trim()
        if (code.length !in 6..128 || code.any { it.isISOControl() }) {
            throw Unreachable("abook.link returned a search code DUCK cannot use.")
        }
        data class IndexEntry(val key: String, val name: String, val run: suspend (String) -> ByteArray)
        val chain = buildList {
            if (king != null) add(IndexEntry("nzbking", "NZBKing") { king.find(it) })
            add(IndexEntry("nzbindex", "NZBIndex") { findOnNzbIndex(it) })
            if (easy != null) add(IndexEntry("easynews", "EasyNews") { easy.find(it) })
            add(IndexEntry("binsearch", "Binsearch") { findOnBinsearch(it) })
        }
        val outcomes = mutableListOf<String>()
        for (ix in chain) {
            onStep(GrabStep(ix.key, "Searching ${ix.name}…", GrabState.Running))
            try {
                val nzb = ix.run(code)
                onStep(GrabStep(ix.key, "Found on ${ix.name}", GrabState.Done))
                return nzb
            } catch (miss: IndexMiss) {
                val text = "${ix.name}: ${miss.reason}"
                onStep(GrabStep(ix.key, text, if (miss.missed) GrabState.Missed else GrabState.Failed))
                outcomes += text
            }
        }
        val hint = when {
            king == null -> " Older posts may need a free NZBKing account."
            easy == null -> " Older posts may need an EasyNews account."
            else -> ""
        }
        throw Unreachable("No index has this release. ${outcomes.joinToString("; ")}.$hint")
    }

    private suspend fun findOnNzbIndex(code: String): ByteArray {
        val base = nzbIndexOrigin.trimEnd('/')
        val body = fetchText(http, "$base/api/search?q=${urlEncode(code)}", SEARCH_LIMIT)
        val parsed = runCatching { json.decodeFromString<NzbIndexResp>(body) }.getOrNull()
        val items = parsed?.takeIf { !it.error }?.data?.content ?: throw IndexMiss.Unrecognised()
        val ids = items.filter { it.complete && UUID_REGEX.matches(it.id) && containsToken(it.name, code) }.map { it.id }.distinct()
        val id = only(ids)
        return downloadNzb(http, "$base/api/download/$id.nzb")
    }

    private suspend fun findOnBinsearch(code: String): ByteArray {
        val base = binsearchOrigin.trimEnd('/')
        val html = fetchText(http, "$base/search?q=${urlEncode(code)}", SEARCH_LIMIT)
        if (!Regex("<table\\b", RegexOption.IGNORE_CASE).containsMatchIn(html)) throw IndexMiss.Unrecognised()
        val ids = parseBinsearchResults(html, code)
        val id = only(ids)
        return downloadNzb(http, "$base/nzb?${urlEncode(id)}=on")
    }
}

// ---- HTML parsing, XXE-hardened NZB XML validation & canonicalization

private fun hasCssClass(html: String, className: String): Boolean =
    Regex("""class\s*=\s*['"](?:[^'"]*\s)?${Regex.escape(className)}(?:\s[^'"]*)?['"]""", RegexOption.IGNORE_CASE).containsMatchIn(html)

private fun extractBalancedDivBody(html: String, openTagEnd: Int): String? {
    val divTag = Regex("""<(/?)div\b[^>]*>""", RegexOption.IGNORE_CASE)
    var depth = 1
    for (m in divTag.findAll(html, openTagEnd)) {
        if (m.groupValues[1] == "/") {
            depth--
            if (depth == 0) return html.substring(openTagEnd, m.range.first)
        } else if (!m.value.endsWith("/>")) {
            depth++
        }
    }
    return null
}

internal fun parseKingResults(html: String, code: String): List<String> {
    val rowOpen = Regex("""<div\b[^>]*class\s*=\s*['"](?:[^'"]*\s)?search-result(?:\s[^'"]*)?['"][^>]*>""", RegexOption.IGNORE_CASE)
    val subjOpen = Regex("""<div\b[^>]*class\s*=\s*['"](?:[^'"]*\s)?search-subject(?:\s[^'"]*)?['"][^>]*>""", RegexOption.IGNORE_CASE)
    val nzbInput = Regex("""<input\b[^>]*\bname\s*=\s*['"]nzb['"][^>]*\bvalue\s*=\s*['"]([0-9a-f]{24})['"]|<input\b[^>]*\bvalue\s*=\s*['"]([0-9a-f]{24})['"][^>]*\bname\s*=\s*['"]nzb['"]""", RegexOption.IGNORE_CASE)
    val matches = rowOpen.findAll(html).toList()
    if (matches.isEmpty()) return emptyList()
    val ids = mutableListOf<String>()
    var matched = false
    for (idx in matches.indices) {
        val start = matches[idx].range.last + 1
        val end = if (idx + 1 < matches.size) matches[idx + 1].range.first else html.length
        val row = extractBalancedDivBody(html, start) ?: html.substring(start, end)
        val sm = subjOpen.find(row) ?: continue
        val cellHtml = extractBalancedDivBody(row, sm.range.last + 1) ?: continue
        val fullCellText = unescapeHtml(stripTags(cellHtml))
        val ownText = unescapeHtml(stripTags(cellHtml.replace(Regex("""<(a|button|span)\b[^>]*>.*?</\1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")))
        val parts = KING_PARTS_REGEX.find(fullCellText)
        val incompleteParts = parts != null && run {
            val got = parts.groupValues[1].toLongOrNull() ?: 0L
            val tot = parts.groupValues[2].toLongOrNull() ?: 0L
            got <= 0L || got != tot
        }
        if (!containsToken(ownText, code) || incompleteParts) continue
        matched = true
        val id = nzbInput.find(row)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
        if (id != null && KING_ID_REGEX.matches(id)) ids += id.lowercase()
    }
    if (matched && ids.isEmpty()) throw IndexMiss.Unrecognised()
    return ids.distinct()
}

internal fun parseBinsearchResults(html: String, code: String): List<String> {
    val rows = Regex("""<tr\b[^>]*>(.*?)</tr>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).findAll(html)
    val detailLinks = Regex("""<a\b[^>]*href\s*=\s*['"]/details/[^'"]*['"][^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    val completeSpan = Regex("""<span\b[^>]*class\s*=\s*['"](?:[^'"]*\s)?complete(?:\s[^'"]*)?['"]""", RegexOption.IGNORE_CASE)
    val ids = mutableListOf<String>()
    for (m in rows) {
        val row = m.groupValues[1]
        val cb = Regex("""<input\b[^>]*type\s*=\s*['"]checkbox['"][^>]*name\s*=\s*['"]([^'"]+)['"]|<input\b[^>]*name\s*=\s*['"]([^'"]+)['"][^>]*type\s*=\s*['"]checkbox['"]""", RegexOption.IGNORE_CASE)
            .find(row)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } } ?: continue
        if (!isBinsearchCollection(cb)) continue
        if (!completeSpan.containsMatchIn(row)) continue
        val anyMatch = detailLinks.findAll(row).any { link ->
            containsToken(unescapeHtml(stripTags(link.groupValues[1])), code)
        }
        if (anyMatch) ids += cb
    }
    return ids.distinct()
}

internal fun extractCsrfToken(html: String): String? {
    val form = Regex("""<form\b[^>]*action\s*=\s*['"]/signin/['"][^>]*>(.*?)</form>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .find(html)?.groupValues?.get(1) ?: html
    return Regex("""<input\b[^>]*name\s*=\s*['"]csrfmiddlewaretoken['"][^>]*value\s*=\s*['"]([^'"]+)['"]|<input\b[^>]*value\s*=\s*['"]([^'"]+)['"][^>]*name\s*=\s*['"]csrfmiddlewaretoken['"]""", RegexOption.IGNORE_CASE)
        .find(form)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
}

internal fun isBinsearchCollection(id: String): Boolean {
    val decoded = runCatching { String(Base64.getDecoder().decode(id), StandardCharsets.UTF_8) }.getOrNull() ?: return false
    return UUID_REGEX.matches(decoded)
}

/** Reports whether [code] appears in [s] without adjoining ASCII letters or digits. */
internal fun containsToken(s: String, code: String): Boolean {
    if (code.isEmpty()) return false
    var offset = 0
    while (true) {
        val i = s.indexOf(code, offset)
        if (i < 0) return false
        val start = i
        val end = i + code.length
        if (!isAsciiAlnumAt(s, start - 1) && !isAsciiAlnumAt(s, end)) return true
        offset = start + 1
    }
}

private fun isAsciiAlnumAt(s: String, i: Int): Boolean {
    if (i !in s.indices) return false
    val c = s[i]
    return c in '0'..'9' || c in 'a'..'z' || c in 'A'..'Z'
}

private fun only(ids: List<String>): String = when (ids.size) {
    0 -> throw IndexMiss.NoMatch()
    1 -> ids[0]
    else -> throw IndexMiss.Several()
}

private fun hasNonUtf8BomOrNul(data: ByteArray): Boolean {
    if (data.size >= 2) {
        val b0 = data[0].toInt() and 0xFF
        val b1 = data[1].toInt() and 0xFF
        if ((b0 == 0xFF && b1 == 0xFE) || (b0 == 0xFE && b1 == 0xFF)) return true // UTF-16/UTF-32 BOM
    }
    if (data.size >= 4) {
        val b0 = data[0].toInt() and 0xFF; val b1 = data[1].toInt() and 0xFF
        val b2 = data[2].toInt() and 0xFF; val b3 = data[3].toInt() and 0xFF
        if (b0 == 0x00 && b1 == 0x00 && b2 == 0xFE && b3 == 0xFF) return true // UTF-32BE BOM
    }
    // Reject NUL bytes (UTF-16 without BOM or binary garbage).
    val checkLen = minOf(data.size, 8192)
    for (i in 0 until checkLen) if (data[i].toInt() == 0) return true
    return false
}

/** Strips UTF-8 BOM and rewrites Latin-1 / Windows-1252 declared NZBs to UTF-8. */
internal fun utf8Nzb(raw: ByteArray): ByteArray {
    val data = if (raw.size >= 3 && (raw[0].toInt() and 0xFF) == 0xEF && (raw[1].toInt() and 0xFF) == 0xBB && (raw[2].toInt() and 0xFF) == 0xBF) {
        raw.copyOfRange(3, raw.size)
    } else raw
    val head = String(data, 0, minOf(data.size, 256), StandardCharsets.ISO_8859_1)
    val match = XML_ENC_REGEX.find(head) ?: return data
    val enc = match.groupValues[1].lowercase()
    val charset: Charset = when (enc) {
        "iso-8859-1", "iso_8859-1", "latin1", "latin-1", "us-ascii", "iso-8859-15" -> StandardCharsets.ISO_8859_1
        "windows-1252", "cp1252" -> runCatching { Charset.forName("windows-1252") }.getOrDefault(StandardCharsets.ISO_8859_1)
        else -> return data
    }
    val range = match.groups[1]!!.range
    val restDecoded = String(data, range.last + 1, data.size - (range.last + 1), charset)
    val prefix = data.copyOfRange(0, range.first)
    return prefix + "UTF-8".toByteArray(StandardCharsets.UTF_8) + restDecoded.toByteArray(StandardCharsets.UTF_8)
}

private data class ParsedNzbSegment(val bytes: Long, val number: Long, val messageId: String)
private data class ParsedNzbFile(val poster: String, val date: String, val subject: String, val groups: List<String>, val segments: List<ParsedNzbSegment>)

/**
 * Validates an NZB document safely (UTF-16/XXE/entity/Billion-Laughs blocked via SAX LexicalHandler & DeclHandler
 * regardless of prolog size) and re-emits clean canonical UTF-8 NZB XML with no DOCTYPE/DTD.
 */
internal fun validateAndNormalizeNzb(raw: ByteArray): ByteArray {
    if (raw.isEmpty() || raw.size.toLong() > NZB_LIMIT || hasNonUtf8BomOrNul(raw)) throw IndexMiss.Unusable()
    val data = utf8Nzb(raw)
    val files = parseNzbStructure(data) ?: throw IndexMiss.Unusable()
    return renderCanonicalNzb(files)
}

private fun parseNzbStructure(data: ByteArray): List<ParsedNzbFile>? {
    val factory = SAXParserFactory.newInstance().apply {
        isNamespaceAware = true
        val _ = runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
        val _ = runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        val _ = runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        val _ = runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
    }
    val stack = ArrayDeque<String>()
    var rootSeen = false
    var dtdSeen = false
    var invalid = false

    val parsedFiles = mutableListOf<ParsedNzbFile>()
    var curPoster = ""; var curDate = ""; var curSubject = ""
    var curGroups = mutableListOf<String>()
    var curSegments = mutableListOf<ParsedNzbSegment>()
    var curSegBytes = 0L; var curSegNum = 0L
    var textBuf = StringBuilder()

    val handler = object : DefaultHandler(), LexicalHandler, DeclHandler {
        override fun resolveEntity(publicId: String?, systemId: String?): InputSource = InputSource(StringReader(""))

        override fun startDTD(name: String?, publicId: String?, systemId: String?) {
            if (rootSeen || dtdSeen || name != "nzb") { invalid = true; return }
            if (systemId.isNullOrBlank() || '[' in systemId || ']' in systemId) { invalid = true; return }
            dtdSeen = true
        }
        override fun endDTD() {}
        override fun startEntity(name: String?) {
            if (name != null && name != "[dtd]" && name !in ALLOWED_PREDEFINED_ENTITIES) invalid = true
        }
        override fun endEntity(name: String?) {}
        override fun startCDATA() {}
        override fun endCDATA() {}
        override fun comment(ch: CharArray?, start: Int, length: Int) {}

        // Reject ALL entity declarations (blocks XXE & Billion Laughs regardless of offset).
        override fun internalEntityDecl(name: String?, value: String?) { invalid = true }
        override fun externalEntityDecl(name: String?, publicId: String?, systemId: String?) { invalid = true }
        override fun elementDecl(name: String?, model: String?) {}
        override fun attributeDecl(eName: String?, aName: String?, type: String?, mode: String?, value: String?) {}
        override fun unparsedEntityDecl(name: String?, publicId: String?, systemId: String?, notationName: String?) { invalid = true }

        override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes?) {
            if (invalid) return
            val name = (localName?.ifEmpty { qName } ?: "").substringAfter(':')
            if (stack.size >= 32 || (stack.size == 4 && stack.last() == "segment")) {
                invalid = true; return
            }
            if (stack.isEmpty()) {
                val ns = uri.orEmpty()
                if (rootSeen || name != "nzb" || (ns.isNotEmpty() && ns != "http://www.newzbin.com/DTD/2003/nzb" && ns != "https://www.newzbin.com/DTD/2003/nzb")) {
                    invalid = true; return
                }
                rootSeen = true
            } else if (name == "file" && stack.size == 1) {
                curPoster = attrs?.getValue("poster").orEmpty()
                curDate = attrs?.getValue("date").orEmpty()
                curSubject = attrs?.getValue("subject").orEmpty()
                curGroups = mutableListOf()
                curSegments = mutableListOf()
            } else if (name == "group" && stack.size == 3 && stack.elementAt(1) == "file" && stack.elementAt(2) == "groups") {
                textBuf = StringBuilder()
            } else if (name == "segment" && stack.size == 3 && stack.elementAt(1) == "file" && stack.elementAt(2) == "segments") {
                val b = attrs?.getValue("bytes")?.toLongOrNull()
                val n = attrs?.getValue("number")?.toLongOrNull()
                if (b == null || b <= 0 || n == null || n <= 0) {
                    invalid = true; return
                }
                curSegBytes = b
                curSegNum = n
                textBuf = StringBuilder()
            }
            stack.addLast(name)
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (invalid) return
            if (stack.size == 4 && stack.elementAt(1) == "file" && (stack.elementAt(3) == "segment" || stack.elementAt(3) == "group")) {
                if (textBuf.length + length > 2048) { invalid = true; return }
                textBuf.append(ch, start, length)
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            if (invalid || stack.isEmpty()) { invalid = true; return }
            if (stack.size == 2 && stack.elementAt(1) == "file") {
                if (curSegments.isEmpty()) { invalid = true; return }
                parsedFiles += ParsedNzbFile(curPoster, curDate, curSubject, curGroups, curSegments)
            } else if (stack.size == 4 && stack.elementAt(1) == "file" && stack.elementAt(2) == "groups" && stack.elementAt(3) == "group") {
                val g = textBuf.toString().trim()
                if (g.isNotEmpty() && !g.any { it.isISOControl() }) curGroups += g
            } else if (stack.size == 4 && stack.elementAt(1) == "file" && stack.elementAt(2) == "segments" && stack.elementAt(3) == "segment") {
                val id = textBuf.toString().trim()
                if (id.isEmpty() || id.any { it.isWhitespace() || it.isISOControl() }) {
                    invalid = true; return
                }
                curSegments += ParsedNzbSegment(curSegBytes, curSegNum, id)
            }
            stack.removeLast()
        }
    }

    return try {
        val parser = factory.newSAXParser()
        val reader = parser.xmlReader
        reader.contentHandler = handler
        reader.dtdHandler = handler
        reader.entityResolver = handler
        val _ = runCatching { reader.setProperty("http://xml.org/sax/properties/lexical-handler", handler) }
        val _ = runCatching { reader.setProperty("http://xml.org/sax/properties/declaration-handler", handler) }
        reader.parse(InputSource(ByteArrayInputStream(data)))
        if (!invalid && rootSeen && stack.isEmpty() && parsedFiles.isNotEmpty()) parsedFiles else null
    } catch (_: Exception) {
        null
    }
}

private fun renderCanonicalNzb(files: List<ParsedNzbFile>): ByteArray {
    val sb = StringBuilder(4096)
    sb.append("""<?xml version="1.0" encoding="UTF-8"?>""")
    sb.append('\n')
    sb.append("""<nzb xmlns="http://www.newzbin.com/DTD/2003/nzb">""")
    for (f in files) {
        sb.append("\n<file poster=\"").append(escapeXml(f.poster))
            .append("\" date=\"").append(escapeXml(f.date))
            .append("\" subject=\"").append(escapeXml(f.subject)).append("\">")
        if (f.groups.isNotEmpty()) {
            sb.append("<groups>")
            for (g in f.groups) sb.append("<group>").append(escapeXml(g)).append("</group>")
            sb.append("</groups>")
        }
        sb.append("<segments>")
        for (s in f.segments) {
            sb.append("<segment bytes=\"").append(s.bytes)
                .append("\" number=\"").append(s.number).append("\">")
                .append(escapeXml(s.messageId)).append("</segment>")
        }
        sb.append("</segments></file>")
    }
    sb.append("\n</nzb>\n")
    return sb.toString().toByteArray(StandardCharsets.UTF_8)
}

private fun escapeXml(s: String): String = buildString(s.length) {
    for (c in s) {
        when (c) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&apos;")
            else -> if (!c.isISOControl() || c == '\t' || c == '\n' || c == '\r') append(c)
        }
    }
}

internal fun nzbSubjects(data: ByteArray): List<String> =
    parseNzbStructure(data)?.map { it.subject }.orEmpty()

/** Sanitizes a release title into a safe downloader job/folder name capped at 180 UTF-8 bytes. */
internal fun abookJobName(title: String, fallback: String): String {
    val cleaned = buildString(title.length) {
        for (c in title) {
            append(if (c == '/' || c == '\\' || c.isISOControl()) ' ' else c)
        }
    }.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ").trim('.', ' ')
    val capped = trimUtf8Bytes(cleaned, 180).trim('.', ' ')
    return capped.ifEmpty { fallback }
}

private fun trimUtf8Bytes(s: String, maxBytes: Int): String {
    val out = StringBuilder(minOf(s.length, maxBytes))
    var bytes = 0
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        val cpBytes = when {
            cp <= 0x7F -> 1
            cp <= 0x7FF -> 2
            cp <= 0xFFFF -> 3
            else -> 4
        }
        if (bytes + cpBytes > maxBytes) break
        out.appendCodePoint(cp)
        bytes += cpBytes
        i += Character.charCount(cp)
    }
    return out.toString()
}

private suspend fun fetchText(http: OkHttpClient, url: String, limit: Long): String =
    String(fetchBytes(http, url, limit), StandardCharsets.UTF_8)

private suspend fun downloadNzb(http: OkHttpClient, url: String): ByteArray =
    validateAndNormalizeNzb(fetchBytes(http, url, NZB_LIMIT))

private suspend fun fetchBytes(http: OkHttpClient, url: String, limit: Long): ByteArray {
    val req = Request.Builder().url(url).header("User-Agent", "DUCK").get().build()
    return try {
        val r = http.newCall(req).awaitResponse()
        withContext(Dispatchers.IO) {
            r.use { resp ->
                if (resp.code == 401 || resp.code == 403) throw IndexMiss.Unauthorized()
                if (resp.code !in 200..299) throw IndexMiss.Unavailable()
                readBoundedBytes(resp.body.byteStream(), limit)
            }
        }
    } catch (e: IndexMiss) {
        throw e
    } catch (_: SocketTimeoutException) {
        throw IndexMiss.TimedOut()
    } catch (_: IOException) {
        throw IndexMiss.Unavailable()
    }
}

private fun stripTags(html: String): String = html.replace(Regex("<[^>]*>"), " ")

internal fun unescapeHtml(s: String): String = s
    .replace("&quot;", "\"")
    .replace("&apos;", "'")
    .replace("&#39;", "'")
    .replace("&#x27;", "'")
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&nbsp;", " ")
    .replace(Regex("&#x([0-9a-fA-F]{1,6});")) { m ->
        m.groupValues[1].toIntOrNull(16)?.takeIf { Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) } ?: m.value
    }
    .replace(Regex("&#(\\d{1,7});")) { m ->
        m.groupValues[1].toIntOrNull()?.takeIf { Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) } ?: m.value
    }
    .replace("&amp;", "&")

private fun cleanText(raw: String, maxChars: Int): String {
    val stripped = buildString(raw.length) {
        for (c in raw) {
            if (!c.isISOControl() || c == '\n' || c == '\t') append(c)
        }
    }.trim()
    return if (stripped.length > maxChars) stripped.take(maxChars).trimEnd() else stripped
}

/** Only accepts external HTTPS cover URLs (blocks cleartext HTTP and local/private SSRF hosts). */
internal fun safeCoverUrl(raw: String): String {
    val clean = raw.trim()
    if (clean.isEmpty()) return ""
    val u = clean.toHttpUrlOrNull() ?: return ""
    if (!u.isHttps || u.host.isEmpty() || u.username.isNotEmpty() || u.password.isNotEmpty() || isLocalOrPrivateHost(u.host)) return ""
    return u.newBuilder().fragment(null).build().toString()
}

private fun parseIsoInstant(raw: String?): Instant? =
    raw?.trim()?.takeIf { it.isNotEmpty() }?.let { runCatching { Instant.parse(it) }.getOrNull() }

private fun trimCodePoints(s: String, max: Int): String {
    var count = 0
    var i = 0
    while (i < s.length) {
        if (count == max) return s.substring(0, i).trim()
        i += Character.charCount(s.codePointAt(i))
        count++
    }
    return s
}

internal fun formatRetryAfter(raw: String?): String {
    val secs = raw?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: return ""
    return when {
        secs >= 3600 -> "${secs / 3600}h${(secs % 3600) / 60}m"
        secs >= 60 -> "${secs / 60}m"
        else -> "${secs}s"
    }
}

private fun urlEncode(s: String): String = URLEncoder.encode(s, "UTF-8")
