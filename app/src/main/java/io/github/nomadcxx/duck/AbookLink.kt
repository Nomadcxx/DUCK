package io.github.nomadcxx.duck

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.ConnectionPool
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
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.StringReader
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Base64
import java.util.concurrent.TimeUnit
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
    val configured get() = apiKey.startsWith("abook_") && apiKey.length > 6
    val hasNzbKing get() = nzbKingUser.isNotBlank() && nzbKingPass.isNotBlank()
    val hasEasyNews get() = easyNewsUser.isNotBlank() && easyNewsPass.isNotBlank()
}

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
    val author: String = "",
    val narrator: String = "",
    val format: String = "",
    val duration: String = "",
    val sizeBytes: Long = 0,
    val description: String = "",
    val coverUrl: String = "",
    val sourceUrl: String = "",
    val board: AbookBoard? = null,
    val boardName: String = "",
    val publishedAt: Instant? = null,
    val detailed: Boolean = false,
)

data class AbookPage(val items: List<AbookEntry>, val nextBefore: String? = null)

data class AbookUnlock(
    val discussionId: String,
    val postId: String,
    val searchString: String,
    val password: String,
    val thanked: Boolean,
)

enum class GrabState { Running, Done, Missed, Failed }

data class GrabStep(val key: String, val text: String, val state: GrabState)

// ---- abook.link Developer API (/api/abook/v1/)

private val VALID_ABOOK_ID = Regex("^[1-9][0-9]{0,11}$")
private const val ABOOK_UNLOCK_RETRY = "abook.link may have recorded the thanks; confirming again is safe."
private const val ABOOK_API_LIMIT = 2L shl 20

@Serializable private data class AbookErrEnv(val error: AbookErrBody? = null)
@Serializable private data class AbookErrBody(val code: String = "")
@Serializable private data class AbookBoardDto(val slug: String = "", val name: String = "")
@Serializable private data class AbookBookDto(val title: String? = null, val author: String? = null, val narrator: String? = null, val format: String? = null)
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

    // Redirects stay off so the Bearer API key never leaks across origins.
    private val http = OkHttpClient.Builder()
        .followRedirects(false)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    // Single-shot non-retrying client for POST /unlock (matching Api.once).
    private val once = http.newBuilder()
        .retryOnConnectionFailure(false)
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .addNetworkInterceptor { chain ->
            val r = chain.proceed(chain.request())
            if (r.code == 503) r.newBuilder().removeHeader("Retry-After").build() else r
        }
        .build()

    init {
        if (!apiKey.startsWith("abook_") || apiKey.length <= "abook_".length) {
            throw Refused(400, "abook.link API key must start with abook_")
        }
        val clean = endpoint.trim()
        val parsed = clean.toHttpUrlOrNull()
        if (parsed == null || (parsed.scheme != "http" && parsed.scheme != "https") ||
            parsed.host.isEmpty() || parsed.username.isNotEmpty() || parsed.password.isNotEmpty() ||
            parsed.encodedQuery != null || '#' in clean
        ) {
            throw Refused(400, "Invalid abook.link address.")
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
        val id = item.id.ifEmpty { entry.id }
        if (!VALID_ABOOK_ID.matches(id)) throw Unreachable("abook.link returned an unexpected reply.")
        val detail = item.details
        val board = AbookBoard.fromSlug(item.board?.slug) ?: entry.board
        return entry.copy(
            id = id,
            title = cleanText(item.subject, 300).ifEmpty { entry.title },
            author = cleanText(item.book.author.orEmpty(), 200).ifEmpty { entry.author },
            narrator = cleanText(detail?.narrator.orEmpty(), 200).ifEmpty { cleanText(item.book.narrator.orEmpty(), 200) }.ifEmpty { entry.narrator },
            format = cleanText(detail?.format.orEmpty().uppercase(), 50).ifEmpty { cleanText(item.book.format.orEmpty().uppercase(), 50) }.ifEmpty { entry.format },
            duration = cleanText(detail?.duration.orEmpty(), 80).ifEmpty { entry.duration },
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
        withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url(baseUrl + path)
                .header("Authorization", "Bearer $apiKey")
                .header("Accept", "application/json")
                .header("User-Agent", "DUCK")
                .apply {
                    if (method == "POST") post(okhttp3.RequestBody.EMPTY) else get()
                }
                .build()
            try {
                client.newCall(req).execute().use { r ->
                    val bytes = readBounded(r.body.byteStream(), ABOOK_API_LIMIT)
                    RawReply(r.code, String(bytes, StandardCharsets.UTF_8), r.header("Retry-After"))
                }
            } catch (_: IOException) {
                if (method == "POST") throw Unreachable(ABOOK_UNLOCK_RETRY)
                throw Unreachable("abook.link did not answer.")
            }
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
                author = cleanText(item.book.author.orEmpty(), 200),
                narrator = cleanText(item.book.narrator.orEmpty(), 200),
                format = cleanText(item.book.format.orEmpty().uppercase(), 50),
                sourceUrl = safeSourceUrl(item.url, item.id),
                board = board,
                boardName = cleanText(item.board?.name.orEmpty(), 80).ifEmpty { board?.label.orEmpty() },
                publishedAt = parseIsoInstant(item.createdAt),
            )
        }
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

private val UUID_REGEX = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
private val KING_ID_REGEX = Regex("^[0-9a-f]{24}$")
private val KING_PARTS_REGEX = Regex("parts:\\s*(\\d+)/(\\d+)", RegexOption.IGNORE_CASE)
private val XML_ENC_REGEX = Regex("""^<\?xml[^>]*\sencoding\s*=\s*["']([A-Za-z0-9._-]+)["']""")
private val NZB_DTD_REGEX = Regex("""^<!DOCTYPE\s+nzb\s+(?:SYSTEM\s+|PUBLIC\s+(?:"[^"]*"|'[^']*')\s+)(?:"[^"<>\[\]]+"|'[^'<>\[\]]+')\s*>$""")
private val DOCTYPE_SCAN = Regex("""<!DOCTYPE[^>]*>""", RegexOption.IGNORE_CASE)
private val ENTITY_SCAN = Regex("""<!ENTITY\b""", RegexOption.IGNORE_CASE)

private sealed class IndexMiss(val reason: String, val missed: Boolean = false) : Exception(reason) {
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
    private val http = OkHttpClient.Builder()
        .followRedirects(false)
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
        } catch (e: IndexMiss.Unauthorized) {
            throw Refused(401, "NZBKing did not accept the login.")
        } catch (e: IndexMiss.Unrecognised) {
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
        if ("did not match any documents" in page) throw IndexMiss.NoMatch()
        if (isSignedOut(page)) {
            signIn()
            page = fetchText(http, ref, SEARCH_LIMIT)
            if (isSignedOut(page)) throw IndexMiss.Unauthorized()
        }
        if (!Regex("""class\s*=\s*['"][^'"]*\bsearch-results\b[^'"]*['"]""").containsMatchIn(page)) {
            throw IndexMiss.Unrecognised()
        }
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
        val body = withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url("$base/signin/")
                .header("Origin", base)
                .header("Referer", "$base/signin.html")
                .header("User-Agent", "DUCK")
                .post(form)
                .build()
            try {
                http.newCall(req).execute().use { r ->
                    if (r.code == 401 || r.code == 403) throw IndexMiss.Unauthorized()
                    if (r.code !in 200..299) throw IndexMiss.Unavailable()
                    String(readBounded(r.body.byteStream(), 1L shl 20), StandardCharsets.UTF_8)
                }
            } catch (e: IndexMiss) {
                throw e
            } catch (_: java.net.SocketTimeoutException) {
                throw IndexMiss.TimedOut()
            } catch (_: IOException) {
                throw IndexMiss.Unavailable()
            }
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
    private val http = OkHttpClient.Builder()
        .followRedirects(false)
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

    private suspend fun send(method: String, url: String, body: okhttp3.RequestBody?, limit: Long): ByteArray = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(url)
            .header("Authorization", auth)
            .header("User-Agent", "DUCK")
            .method(method, body)
            .build()
        try {
            http.newCall(req).execute().use { r ->
                if (r.code == 401 || r.code == 403) throw IndexMiss.Unauthorized()
                if (r.code !in 200..299) throw IndexMiss.Unavailable()
                readBounded(r.body.byteStream(), limit)
            }
        } catch (e: IndexMiss) {
            throw e
        } catch (_: java.net.SocketTimeoutException) {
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
    private val http = OkHttpClient.Builder()
        .followRedirects(false)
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
        val ids = items.filter { it.complete && UUID_REGEX.matches(it.id) && containsToken(it.name, code) }.map { it.id }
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

// ---- HTML parsing, NZB XML validation & helpers (pure Kotlin, zero extra dependencies)

internal fun parseKingResults(html: String, code: String): List<String> {
    val chunks = Regex("""<div\b[^>]*class\s*=\s*['"][^'"]*\bsearch-result\b[^'"]*['"][^>]*>""", RegexOption.IGNORE_CASE).split(html)
    if (chunks.size <= 1) return emptyList()
    val ids = mutableListOf<String>()
    var matched = false
    for (row in chunks.drop(1)) {
        val subjMatch = Regex("""<div\b[^>]*class\s*=\s*['"][^'"]*\bsearch-subject\b[^'"]*['"][^>]*>(.*?)</div>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(row)
            ?: continue
        val cellHtml = subjMatch.groupValues[1]
        val fullCellText = unescapeHtml(stripTags(cellHtml))
        // Subject is the direct text inside .search-subject before child links/buttons.
        val ownText = unescapeHtml(stripTags(cellHtml.replace(Regex("""<(a|button|span)\b[^>]*>.*?</\1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")))
        val parts = KING_PARTS_REGEX.find(fullCellText)
        if (!containsToken(ownText, code) || (parts != null && parts.groupValues[1] != parts.groupValues[2])) continue
        matched = true
        val id = Regex("""<input\b[^>]*\bname\s*=\s*['"]nzb['"][^>]*\bvalue\s*=\s*['"]([0-9a-f]{24})['"]|<input\b[^>]*\bvalue\s*=\s*['"]([0-9a-f]{24})['"][^>]*\bname\s*=\s*['"]nzb['"]""", RegexOption.IGNORE_CASE)
            .find(row)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
        if (id != null && KING_ID_REGEX.matches(id)) ids += id
    }
    if (matched && ids.isEmpty()) throw IndexMiss.Unrecognised()
    return ids
}

internal fun parseBinsearchResults(html: String, code: String): List<String> {
    val rows = Regex("""<tr\b[^>]*>(.*?)</tr>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).findAll(html)
    val ids = mutableListOf<String>()
    for (m in rows) {
        val row = m.groupValues[1]
        val cb = Regex("""<input\b[^>]*type\s*=\s*['"]checkbox['"][^>]*name\s*=\s*['"]([^'"]+)['"]|<input\b[^>]*name\s*=\s*['"]([^'"]+)['"][^>]*type\s*=\s*['"]checkbox['"]""", RegexOption.IGNORE_CASE)
            .find(row)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } } ?: continue
        if (!isBinsearchCollection(cb)) continue
        if (!Regex("""<span\b[^>]*class\s*=\s*['"][^'"]*\bcomplete\b[^'"]*['"]""", RegexOption.IGNORE_CASE).containsMatchIn(row)) continue
        val subjectHtml = Regex("""<a\b[^>]*href\s*=\s*['"]/details/[^'"]*['"][^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(row)?.groupValues?.get(1) ?: continue
        val subject = unescapeHtml(stripTags(subjectHtml))
        if (containsToken(subject, code)) ids += cb
    }
    return ids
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

/** Rewrites Latin-1 / ISO-8859-1 declared NZBs to UTF-8 so downloaders always accept them. */
internal fun utf8Nzb(data: ByteArray): ByteArray {
    val head = String(data, 0, minOf(data.size, 256), StandardCharsets.ISO_8859_1)
    val match = XML_ENC_REGEX.find(head) ?: return data
    val enc = match.groupValues[1].lowercase()
    if (enc !in setOf("iso-8859-1", "latin1", "us-ascii")) return data
    val range = match.groups[1]!!.range
    val restLatin = String(data, range.last + 1, data.size - (range.last + 1), StandardCharsets.ISO_8859_1)
    val prefix = data.copyOfRange(0, range.first)
    return prefix + "UTF-8".toByteArray(StandardCharsets.UTF_8) + restLatin.toByteArray(StandardCharsets.UTF_8)
}

/** Validates an NZB document safely (XXE-blocked, structure-checked) and returns UTF-8 bytes. */
internal fun validateAndNormalizeNzb(raw: ByteArray): ByteArray {
    if (raw.isEmpty() || raw.size.toLong() > NZB_LIMIT) throw IndexMiss.Unusable()
    val data = utf8Nzb(raw)
    val prefix = String(data, 0, minOf(data.size, 4096), StandardCharsets.UTF_8)
    if (ENTITY_SCAN.containsMatchIn(prefix)) throw IndexMiss.Unusable()
    val dtds = DOCTYPE_SCAN.findAll(prefix).toList()
    if (dtds.size > 1 || (dtds.size == 1 && !NZB_DTD_REGEX.matches(dtds[0].value.trim()))) {
        throw IndexMiss.Unusable()
    }
    if (!parseNzbStructure(data)) throw IndexMiss.Unusable()
    return data
}

private fun parseNzbStructure(data: ByteArray, collectSubjects: MutableList<String>? = null): Boolean {
    val factory = SAXParserFactory.newInstance().apply {
        isNamespaceAware = true
        val _ = runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        val _ = runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        val _ = runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
    }
    val stack = ArrayDeque<String>()
    var rootSeen = false
    var files = 0
    var segments = 0
    var segmentText = StringBuilder()
    var invalid = false

    val handler = object : DefaultHandler() {
        override fun resolveEntity(publicId: String?, systemId: String?): InputSource = InputSource(StringReader(""))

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
                segments = 0
                attrs?.getValue("subject")?.let { collectSubjects?.add(it) }
            } else if (name == "segment" && stack.size == 3 && stack.elementAt(1) == "file" && stack.elementAt(2) == "segments") {
                val b = attrs?.getValue("bytes")?.toLongOrNull()
                val n = attrs?.getValue("number")?.toLongOrNull()
                if (b == null || b <= 0 || n == null || n <= 0) {
                    invalid = true; return
                }
                segmentText = StringBuilder()
            }
            stack.addLast(name)
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (invalid) return
            if (stack.size == 4 && stack.elementAt(1) == "file" && stack.elementAt(2) == "segments" && stack.elementAt(3) == "segment") {
                segmentText.append(ch, start, length)
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            if (invalid || stack.isEmpty()) { invalid = true; return }
            if (stack.size == 2 && stack.elementAt(1) == "file") {
                if (segments == 0) { invalid = true; return }
                files++
            } else if (stack.size == 4 && stack.elementAt(1) == "file" && stack.elementAt(2) == "segments" && stack.elementAt(3) == "segment") {
                val id = segmentText.toString().trim()
                if (id.isEmpty() || id.any { it.isWhitespace() || it.isISOControl() }) {
                    invalid = true; return
                }
                segments++
            }
            stack.removeLast()
        }
    }

    return try {
        factory.newSAXParser().parse(ByteArrayInputStream(data), handler)
        !invalid && rootSeen && stack.isEmpty() && files > 0
    } catch (_: Exception) {
        false
    }
}

internal fun nzbSubjects(data: ByteArray): List<String> {
    val out = mutableListOf<String>()
    return if (parseNzbStructure(data, out)) out else emptyList()
}

/** Sanitizes a release title into a safe downloader job/folder name (matching Yorkie's JobName). */
internal fun abookJobName(title: String, fallback: String): String {
    val cleaned = buildString(title.length) {
        for (c in title) {
            append(if (c == '/' || c == '\\' || c.isISOControl()) ' ' else c)
        }
    }.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ").trim('.', ' ')
    return cleaned.ifEmpty { fallback }
}

private suspend fun fetchText(http: OkHttpClient, url: String, limit: Long): String =
    String(fetchBytes(http, url, limit), StandardCharsets.UTF_8)

private suspend fun downloadNzb(http: OkHttpClient, url: String): ByteArray =
    validateAndNormalizeNzb(fetchBytes(http, url, NZB_LIMIT))

private suspend fun fetchBytes(http: OkHttpClient, url: String, limit: Long): ByteArray = withContext(Dispatchers.IO) {
    val req = Request.Builder().url(url).header("User-Agent", "DUCK").get().build()
    try {
        http.newCall(req).execute().use { r ->
            if (r.code == 401 || r.code == 403) throw IndexMiss.Unauthorized()
            if (r.code !in 200..299) throw IndexMiss.Unavailable()
            readBounded(r.body.byteStream(), limit)
        }
    } catch (e: IndexMiss) {
        throw e
    } catch (_: java.net.SocketTimeoutException) {
        throw IndexMiss.TimedOut()
    } catch (_: IOException) {
        throw IndexMiss.Unavailable()
    }
}

private fun readBounded(stream: java.io.InputStream, limit: Long): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(16384)
    var total = 0L
    while (true) {
        val n = stream.read(buf)
        if (n < 0) break
        total += n
        if (total > limit) throw IOException("Response exceeded $limit bytes")
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

private fun stripTags(html: String): String = html.replace(Regex("<[^>]*>"), " ")

private fun unescapeHtml(s: String): String = s
    .replace("&quot;", "\"")
    .replace("&apos;", "'")
    .replace("&#39;", "'")
    .replace("&#x27;", "'")
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&nbsp;", " ")
    .replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: m.value }
    .replace("&amp;", "&")

private fun cleanText(raw: String, maxChars: Int): String {
    val stripped = buildString(raw.length) {
        for (c in raw) {
            if (!c.isISOControl() || c == '\n' || c == '\t') append(c)
        }
    }.trim()
    return if (stripped.length > maxChars) stripped.take(maxChars).trimEnd() else stripped
}

private fun safeCoverUrl(raw: String): String {
    val clean = raw.trim()
    if (clean.isEmpty()) return ""
    val u = clean.toHttpUrlOrNull() ?: return ""
    if ((u.scheme != "https" && u.scheme != "http") || u.host.isEmpty() || u.username.isNotEmpty() || u.password.isNotEmpty()) return ""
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
