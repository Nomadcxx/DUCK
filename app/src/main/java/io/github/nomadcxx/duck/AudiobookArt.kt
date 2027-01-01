package io.github.nomadcxx.duck

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Cover art and extra audiobook metadata resolved from Audible, iTunes, or Open Library. */
@Serializable
data class AbookArt(
    val coverUrl: String = "",
    val rating: Double = 0.0,
    val ratingCount: Int = 0,
    val duration: String = "",
    val narrator: String = "",
    val source: String = "",
    val checkedAt: Long = 0L,
)

/** A trending or top-rated audiobook surfaced from public audiobook charts (Apple Books / Audible). */
data class TrendingBook(
    val id: String,
    val title: String,
    val author: String,
    val narrator: String = "",
    val coverUrl: String = "",
    val rating: Double = 0.0,
    val ratingCount: Int = 0,
    val duration: String = "",
    val year: Int = 0,
    val genre: String = "",
    val source: String = "",
)

private const val ART_LIMIT = 2L shl 20
private const val ART_CACHE_MAX = 500
private const val ART_HIT_TTL_SEC = 14L * 86_400L
private const val ART_MISS_TTL_SEC = 24L * 3600L

@Serializable private data class AudibleSearchDto(val products: List<AudibleProductDto> = emptyList())
@Serializable private data class AudibleProductDto(
    val asin: String = "",
    val title: String = "",
    val language: String = "",
    val authors: List<AudiblePersonDto> = emptyList(),
    val narrators: List<AudiblePersonDto> = emptyList(),
    @SerialName("product_images") val productImages: Map<String, String> = emptyMap(),
    @SerialName("runtime_length_min") val runtimeMinutes: Int = 0,
    @SerialName("release_date") val releaseDate: String = "",
    val rating: AudibleRatingDto? = null,
)
@Serializable private data class AudiblePersonDto(val name: String = "")
@Serializable private data class AudibleRatingDto(
    @SerialName("overall_distribution") val overall: AudibleRatingDistDto? = null,
)
@Serializable private data class AudibleRatingDistDto(
    @SerialName("average_rating") val averageRating: Double = 0.0,
    @SerialName("display_average_rating") val displayAverage: JsonPrimitive? = null,
    @SerialName("num_ratings") val count: Int = 0,
) {
    val effectiveAverage: Double
        get() = displayAverage?.contentOrNull?.toDoubleOrNull()?.takeIf { it > 0.0 }
            ?: averageRating.takeIf { it > 0.0 }
            ?: 0.0
}

@Serializable private data class ItunesSearchDto(val results: List<ItunesItemDto> = emptyList())
@Serializable private data class ItunesItemDto(
    val collectionName: String = "",
    val artistName: String = "",
    val artworkUrl100: String = "",
)

@Serializable private data class OpenLibrarySearchDto(val docs: List<OpenLibraryDocDto> = emptyList())
@Serializable private data class OpenLibraryDocDto(
    val title: String = "",
    @SerialName("author_name") val authorName: List<String> = emptyList(),
    @SerialName("cover_i") val coverId: Long = 0L,
)

@Serializable private data class AppleRssEnvelope(val feed: AppleRssFeed? = null)
@Serializable private data class AppleRssFeed(val results: List<AppleRssItem> = emptyList())
@Serializable private data class AppleRssItem(
    val id: String = "",
    val name: String = "",
    val artistName: String = "",
    val releaseDate: String = "",
    val artworkUrl100: String = "",
    val genres: List<AppleRssGenre> = emptyList(),
)
@Serializable private data class AppleRssGenre(val name: String = "")

/**
 * Resolves high-resolution square audiobook covers, ratings, and trending charts without API keys
 * and without consuming abook.link's paced request budget.
 */
class AudiobookArtClient(
    private val audibleOrigin: String = "https://api.audible.com",
    private val itunesOrigin: String = "https://itunes.apple.com",
    private val openLibraryOrigin: String = "https://openlibrary.org",
    private val appleRssOrigin: String = "https://rss.marketingtools.apple.com",
    private val cacheFile: File? = null,
) {
    private val http: OkHttpClient = SharedHttp.base.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val cacheLock = Mutex()
    private val cache = LinkedHashMap<String, AbookArt>()
    private var loadedDisk = false

    suspend fun loadCache(): Map<String, AbookArt> = cacheLock.withLock {
        ensureLoadedLocked()
        cache.toMap()
    }

    /**
     * Looks up a single release's cover & Audible metadata using Audible -> iTunes -> Open Library.
     * Throws [IOException] when nothing was found and a source did not answer.
     */
    suspend fun resolve(entry: AbookEntry): AbookArt? {
        val key = artCacheKey(entry)
        val now = System.currentTimeMillis() / 1000L
        cacheLock.withLock {
            ensureLoadedLocked()
            cache[key]?.let { existing ->
                val ttl = if (existing.coverUrl.isNotEmpty()) ART_HIT_TTL_SEC else ART_MISS_TTL_SEC
                if (now - existing.checkedAt < ttl) {
                    return existing.takeIf { it.coverUrl.isNotEmpty() || it.rating > 0.0 }
                }
            }
        }

        val cleanTitle = cleanBookTitleForLookup(entry.displayTitle)
        val cleanAuthor = entry.author.trim()
        if (cleanTitle.isEmpty()) return null

        // A source that could not be asked is no proof there is no cover, so such a miss is not remembered.
        var unasked: IOException? = null
        suspend fun ask(source: suspend () -> AbookArt?) = try { source() } catch (e: IOException) { unasked = e; null }
        val found = ask { lookupAudible(cleanTitle, cleanAuthor) }
            ?: ask { lookupItunes(cleanTitle, cleanAuthor) }
            ?: ask { lookupOpenLibrary(cleanTitle, cleanAuthor) }
            ?: unasked?.let { throw it }
            ?: AbookArt(checkedAt = now)

        val stamped = found.copy(checkedAt = now)
        cacheLock.withLock {
            ensureLoadedLocked()
            cache[key] = stamped
            trimAndPersistLocked()
        }
        return stamped.takeIf { it.coverUrl.isNotEmpty() || it.rating > 0.0 }
    }

    /** Stores an already-known cover URL (for example from abook.link details) into the local cache. */
    suspend fun rememberDirectCover(entry: AbookEntry, coverUrl: String) {
        val safe = safeCoverUrl(coverUrl)
        if (safe.isEmpty()) return
        val key = artCacheKey(entry)
        val now = System.currentTimeMillis() / 1000L
        cacheLock.withLock {
            ensureLoadedLocked()
            val cur = cache[key]
            if (cur == null || cur.coverUrl.isEmpty()) {
                cache[key] = (cur ?: AbookArt()).copy(coverUrl = safe, source = cur?.source?.ifEmpty { "abook.link" } ?: "abook.link", checkedAt = now)
                trimAndPersistLocked()
            }
        }
    }

    /** Fetches trending audiobooks from Apple Books Top Audiobooks RSS for the user's region (falling back to US). */
    suspend fun trending(country: String = Locale.getDefault().country): List<TrendingBook> {
        val code = country.trim().lowercase(Locale.US).takeIf { it.length == 2 && it.all { c -> c in 'a'..'z' } } ?: "us"
        val countries = if (code == "us") listOf("us") else listOf(code, "us")
        for (cc in countries) {
            val url = "${appleRssOrigin.trimEnd('/')}/api/v2/$cc/audio-books/top/25/audio-books.json"
            val env = fetchOrNull<AppleRssEnvelope>(url) ?: continue
            val mapped = env.feed?.results.orEmpty().mapNotNull { it.toTrendingBook() }
            if (mapped.isNotEmpty()) return mapped
        }
        return emptyList()
    }

    /** Fetches highly rated English audiobooks from Audible's public catalog. */
    suspend fun topRated(limit: Int = 20): List<TrendingBook> {
        val url = "${audibleOrigin.trimEnd('/')}/1.0/catalog/products?num_results=$limit" +
            "&products_sort_by=AvgRating&response_groups=media,contributors,rating,product_attrs&image_sizes=500"
        val resp = fetchOrNull<AudibleSearchDto>(url) ?: return emptyList()
        return resp.products.mapNotNull { p ->
            if (p.language.isNotEmpty() && !p.language.equals("english", ignoreCase = true)) return@mapNotNull null
            val cover = bestAudibleCover(p.productImages)
            val avg = p.rating?.overall?.effectiveAverage ?: 0.0
            val cnt = p.rating?.overall?.count ?: 0
            if (cover.isEmpty() || p.title.isBlank() || cnt < 25) return@mapNotNull null
            TrendingBook(
                id = "aud:${p.asin.ifEmpty { p.title }}",
                title = stripAudiobookSuffix(p.title),
                author = p.authors.firstOrNull()?.name.orEmpty(),
                narrator = p.narrators.firstOrNull()?.name.orEmpty(),
                coverUrl = cover,
                rating = avg,
                ratingCount = cnt,
                duration = formatRuntimeMinutes(p.runtimeMinutes),
                year = p.releaseDate.take(4).toIntOrNull() ?: 0,
                source = "Audible",
            )
        }.distinctBy { normalizeLookup(it.title) to normalizeLookup(it.author) }
    }

    private suspend fun lookupAudible(title: String, author: String): AbookArt? {
        val base = audibleOrigin.trimEnd('/')
        val queries = buildList {
            if (author.isNotEmpty()) {
                add("$base/1.0/catalog/products?title=${enc(title)}&author=${enc(author)}&num_results=4&response_groups=media,contributors,rating,product_attrs&image_sizes=500")
            }
            add("$base/1.0/catalog/products?keywords=${enc("$title $author".trim())}&num_results=4&response_groups=media,contributors,rating,product_attrs&image_sizes=500")
        }
        for (url in queries) {
            val resp = fetchJson<AudibleSearchDto>(url) ?: continue
            val best = resp.products
                .mapNotNull { p ->
                    val cover = bestAudibleCover(p.productImages)
                    if (cover.isEmpty()) return@mapNotNull null
                    val score = matchScore(title, author, p.title, p.authors.joinToString(" ") { it.name })
                    if (score <= 0) return@mapNotNull null
                    score to p
                }
                .maxByOrNull { it.first }
                ?.second
            if (best != null) {
                return AbookArt(
                    coverUrl = bestAudibleCover(best.productImages),
                    rating = best.rating?.overall?.effectiveAverage ?: 0.0,
                    ratingCount = best.rating?.overall?.count ?: 0,
                    duration = formatRuntimeMinutes(best.runtimeMinutes),
                    narrator = best.narrators.firstOrNull()?.name.orEmpty(),
                    source = "Audible",
                )
            }
        }
        return null
    }

    private suspend fun lookupItunes(title: String, author: String): AbookArt? {
        val term = "$title $author".trim()
        val url = "${itunesOrigin.trimEnd('/')}/search?term=${enc(term)}&media=audiobook&limit=4"
        val resp = fetchJson<ItunesSearchDto>(url) ?: return null
        val best = resp.results
            .mapNotNull { item ->
                val hi = upgradeAppleArt(item.artworkUrl100)
                if (hi.isEmpty()) return@mapNotNull null
                val score = matchScore(title, author, item.collectionName, item.artistName)
                if (score <= 0) return@mapNotNull null
                score to hi
            }
            .maxByOrNull { it.first }
            ?.second ?: return null
        return AbookArt(coverUrl = best, source = "Apple Books")
    }

    private suspend fun lookupOpenLibrary(title: String, author: String): AbookArt? {
        val q = buildString {
            append("${openLibraryOrigin.trimEnd('/')}/search.json?title=").append(enc(title))
            if (author.isNotEmpty()) append("&author=").append(enc(author))
            append("&limit=4&fields=cover_i,title,author_name")
        }
        val resp = fetchJson<OpenLibrarySearchDto>(q) ?: return null
        val best = resp.docs
            .mapNotNull { doc ->
                if (doc.coverId <= 0L) return@mapNotNull null
                val cover = safeCoverUrl("https://covers.openlibrary.org/b/id/${doc.coverId}-L.jpg")
                if (cover.isEmpty()) return@mapNotNull null
                val score = matchScore(title, author, doc.title, doc.authorName.joinToString(" "))
                if (score <= 0) return@mapNotNull null
                score to cover
            }
            .maxByOrNull { it.first }
            ?.second ?: return null
        return AbookArt(coverUrl = best, source = "Open Library")
    }

    private suspend inline fun <reified T> fetchOrNull(url: String): T? = try { fetchJson<T>(url) } catch (_: IOException) { null }

    /** Null when the reply makes no sense. Throws [IOException] when there was no usable reply. */
    private suspend inline fun <reified T> fetchJson(url: String): T? {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "DUCK")
            .get()
            .build()
        return try {
            val r = http.newCall(req).awaitResponse()
            val text = withContext(Dispatchers.IO) {
                r.use { resp ->
                    if (resp.code !in 200..299) throw IOException("HTTP ${resp.code}")
                    String(readBoundedBytes(resp.body.byteStream(), ART_LIMIT), StandardCharsets.UTF_8)
                }
            }
            withContext(Dispatchers.Default) {
                try {
                    json.decodeFromString<T>(text)
                } catch (_: SerializationException) {
                    null
                }
            }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private suspend fun ensureLoadedLocked() {
        if (loadedDisk) return
        loadedDisk = true
        val file = cacheFile ?: return
        val raw = withContext(Dispatchers.IO) {
            try {
                if (file.exists() && file.length() <= ART_LIMIT) file.readText(StandardCharsets.UTF_8) else null
            } catch (_: IOException) {
                null
            }
        } ?: return
        val decoded = try {
            json.decodeFromString<Map<String, AbookArt>>(raw)
        } catch (_: SerializationException) {
            emptyMap()
        }
        cache.putAll(decoded)
    }

    private suspend fun trimAndPersistLocked() {
        if (cache.size > ART_CACHE_MAX) {
            val drop = cache.entries.sortedBy { it.value.checkedAt }.take(cache.size - (ART_CACHE_MAX - 50)).map { it.key }
            drop.forEach { cache.remove(it) }
        }
        val file = cacheFile ?: return
        val snapshot = cache.toMap()
        withContext(Dispatchers.IO) {
            try {
                file.parentFile?.mkdirs()
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(json.encodeToString(snapshot), StandardCharsets.UTF_8)
                if (!tmp.renameTo(file)) tmp.delete()
            } catch (_: IOException) {
            }
        }
    }

    private fun AppleRssItem.toTrendingBook(): TrendingBook? {
        val clean = stripAudiobookSuffix(name)
        val art = upgradeAppleArt(artworkUrl100)
        if (clean.isEmpty() || art.isEmpty()) return null
        return TrendingBook(
            id = "apple:${id.ifEmpty { clean }}",
            title = clean,
            author = artistName.trim(),
            coverUrl = art,
            year = releaseDate.take(4).toIntOrNull() ?: 0,
            genre = genres.firstOrNull { !it.name.equals("Audiobooks", ignoreCase = true) }?.name.orEmpty(),
            source = "Trending",
        )
    }
}

internal fun artCacheKey(entry: AbookEntry): String =
    "${normalizeLookup(entry.displayTitle)}|${normalizeLookup(entry.author)}".ifBlank { "id:${entry.id}" }

private fun bestAudibleCover(images: Map<String, String>): String {
    val preferred = images["500"] ?: images["1024"] ?: images.values.firstOrNull().orEmpty()
    return safeCoverUrl(preferred)
}

internal fun upgradeAppleArt(url: String): String {
    val safe = safeCoverUrl(url)
    if (safe.isEmpty()) return ""
    return safe.replace(Regex("/\\d+x\\d+bb\\."), "/600x600bb.")
}

internal fun formatRuntimeMinutes(minutes: Int): String {
    if (minutes <= 0) return ""
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h > 0 && m > 0 -> "${h}h ${m}m"
        h > 0 -> "${h}h"
        else -> "${m}m"
    }
}

/** Removes noisy edition suffixes like "(Unabridged)" or "[M4B]" so Audible/iTunes lookups match cleanly. */
internal fun stripAudiobookSuffix(raw: String): String = raw
    .replace(Regex("""\s*\((?:Unabridged|Abridged|Audiobook|Audio Edition)\)\s*""", RegexOption.IGNORE_CASE), " ")
    .replace(Regex("""\s*\[[^\]]*\]\s*"""), " ")
    .replace(Regex("\\s+"), " ")
    .trim()

internal fun cleanBookTitleForLookup(raw: String): String {
    var s = stripAudiobookSuffix(raw)
    // Trim subtitle after colon only if very long, keep clean main title for high recall.
    if (s.length > 90 && ':' in s) s = s.substringBefore(':').trim()
    return s.take(120)
}

private val STOP_WORDS = setOf("the", "a", "an", "of", "and", "in", "on", "to", "for", "by", "book", "novel", "series", "unabridged", "audiobook")

internal fun normalizeLookup(s: String): String =
    s.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), " ").trim()

/** Scores candidate title + author match. Returns 0 when candidate does not plausibly match. */
internal fun matchScore(wantTitle: String, wantAuthor: String, gotTitle: String, gotAuthor: String): Int {
    val wt = normalizeLookup(stripAudiobookSuffix(wantTitle))
    val gt = normalizeLookup(stripAudiobookSuffix(gotTitle))
    if (wt.isEmpty() || gt.isEmpty()) return 0

    val wantTokens = wt.split(' ').filter { it.length > 1 && it !in STOP_WORDS }.ifEmpty { wt.split(' ') }.toSet()
    val gotTokens = gt.split(' ').filter { it.length > 1 && it !in STOP_WORDS }.ifEmpty { gt.split(' ') }.toSet()
    val overlap = wantTokens.intersect(gotTokens).size
    val titleRatio = overlap.toDouble() / maxOf(wantTokens.size, 1)

    val exactTitle = wt == gt || gt.startsWith("$wt ") || wt.startsWith("$gt ")
    if (!exactTitle && titleRatio < 0.5) return 0

    var score = if (exactTitle) 100 else (titleRatio * 70).toInt()

    val wa = normalizeLookup(wantAuthor)
    val ga = normalizeLookup(gotAuthor)
    if (wa.isNotEmpty() && ga.isNotEmpty()) {
        val waTokens = wa.split(' ').filter { it.length > 1 }.toSet()
        val gaTokens = ga.split(' ').filter { it.length > 1 }.toSet()
        val authorOverlap = waTokens.intersect(gaTokens).size
        val lastNameMatch = wa.substringAfterLast(' ') == ga.substringAfterLast(' ')
        score += when {
            lastNameMatch || authorOverlap > 0 -> 40
            exactTitle && wantTokens.size >= 3 -> -10 // distinctive title, slightly different author formatting
            else -> return 0
        }
    }
    return score
}

private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
