package io.github.nomadcxx.duck

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/** Something to discover. Sonarr knows shows by their TheTVDB id, Radarr knows movies by their TMDB id; 0 means not known yet. */
data class Pick(
    val kind: Kind, val tvdb: Long, val title: String, val year: Int, val overview: String, val poster: String,
    val rating: Double, val genres: List<String>, val made: String, val minutes: Int, val trailer: String = "", val owned: Boolean = false, val tmdb: Long = 0, val backdrop: String = "",
)

/** A row of the Home tab. */
data class Shelf(val name: String, val kind: Kind, val picks: List<Pick>, val credit: String = "", /** Where TMDB has the rest of it. */ val path: String = "")

@Serializable
data class DiscoverMovie(
    val tmdbId: Long = 0, val title: String = "", val year: Int = 0, val overview: String = "", val remotePoster: String = "",
    val ratings: Map<String, Rating> = emptyMap(), val genres: List<String> = emptyList(), val studio: String = "", val runtime: Int = 0,
    val youTubeTrailerId: String = "", val isExisting: Boolean = false, val isExcluded: Boolean = false,
    val isTrending: Boolean = false, val isPopular: Boolean = false, val isRecommendation: Boolean = false,
    val images: List<Art> = emptyList(),
)

@Serializable
data class Art(val coverType: String = "", val remoteUrl: String = "")

@Serializable
data class Rating(val value: Double = 0.0)

private fun safeRemotePicture(raw: String): String {
    val clean = raw.trim()
    if (clean.isEmpty()) return ""
    val u = clean.toHttpUrlOrNull() ?: return ""
    return if (u.isHttps || isHomeHost(u.host)) clean else ""
}

fun DiscoverMovie.pick() = Pick(
    Kind.Radarr, 0, title, year, overview,
    // Full-size posters run to megabytes each. A collection names its poster only among its pictures.
    safeRemotePicture(remotePoster.ifEmpty { images.find { it.coverType == "poster" }?.remoteUrl.orEmpty() }.replace("/t/p/original/", "/t/p/w342/")),
    (ratings["imdb"] ?: ratings["tmdb"])?.value ?: 0.0, genres, studio, runtime, youTubeTrailerId, isExisting, tmdbId,
    safeRemotePicture(images.find { it.coverType == "fanart" }?.remoteUrl.orEmpty().replace("/t/p/original/", "/t/p/w780/")),
)

const val RECOMMENDED = "Recommended for you"

/** Radarr builds these lists itself, so they need no account of their own. */
suspend fun Api.discover(): List<Shelf> {
    val all = get<List<DiscoverMovie>>("importlist/movie?includeRecommendations=true&includeTrending=true&includePopular=true", slow = true).filter { !it.isExcluded && it.tmdbId > 0 }
    fun shelf(name: String, list: List<DiscoverMovie>) = Shelf(name, Kind.Radarr, list.map { it.pick() })
    return listOf(
        shelf("Trending movies", all.filter { it.isTrending }),
        shelf(RECOMMENDED, all.filter { it.isRecommendation && !it.isExisting }),
        shelf("Popular movies", all.filter { it.isPopular }),
    ).filter { it.picks.isNotEmpty() }
}

@Serializable
data class MazeEpisode(val show: MazeShow? = null, @SerialName("_embedded") val embedded: MazeEmbedded? = null)

@Serializable
data class MazeEmbedded(val show: MazeShow? = null)

@Serializable
data class MazeShow(
    val id: Long, val name: String = "", val type: String = "", val genres: List<String> = emptyList(), val premiered: String = "", val averageRuntime: Int = 0,
    val weight: Int = 0, val summary: String = "", val rating: MazeRating = MazeRating(), val network: MazeNetwork? = null, val webChannel: MazeNetwork? = null,
    val externals: MazeIds = MazeIds(), val image: MazeImage? = null,
)

@Serializable data class MazeRating(val average: Double = 0.0)
@Serializable data class MazeNetwork(val name: String = "")
@Serializable data class MazeIds(val thetvdb: Long = 0)
@Serializable data class MazeImage(val medium: String = "")

fun MazeShow.pick() = Pick(
    Kind.Sonarr, externals.thetvdb, name, premiered.take(4).toIntOrNull() ?: 0, plainText(summary), image?.medium.orEmpty().replace("http://", "https://"),
    rating.average, genres, network?.name ?: webChannel?.name.orEmpty(), averageRuntime,
)

/** TVmaze writes its summaries in HTML. */
fun plainText(html: String) = html.replace(Regex("<[^>]*>"), "").replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ").trim()

private val dull = setOf("Talk Show", "News", "Sports", "Game Show", "Variety", "Award Show", "Panel Show")

/** Turns a week of schedules into rows: what started lately, and what most people follow. */
fun shelves(week: List<MazeEpisode>, today: LocalDate): List<Shelf> {
    val shows = week.mapNotNull { it.show ?: it.embedded?.show }.filter { it.type !in dull && it.image != null }.distinctBy { it.id }.sortedByDescending { it.weight }
    val recent = today.minusDays(60)
    val (new, known) = shows.partition { s -> runCatching { LocalDate.parse(s.premiered) >= recent }.getOrDefault(false) }
    return listOf(Shelf("New shows", Kind.Sonarr, new.take(40).map { it.pick() }, MAZE), Shelf("Popular on TV this week", Kind.Sonarr, known.take(40).map { it.pick() }, MAZE)).filter { it.picks.isNotEmpty() }
}
private const val MAZE = "Show listings from TVmaze"

/** TVmaze's public schedule. Asked without anything about the owner. */
object Maze {
    private val http = SharedHttp.base.newBuilder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()

    suspend fun week(today: LocalDate): List<MazeEpisode> = coroutineScope {
        // Their limit is 20 requests in 10 seconds; this makes 14.
        val gate = Semaphore(4)
        (0L..6L).flatMap { back -> today.minusDays(back).let { listOf("schedule/web?date=$it", "schedule?country=US&date=$it") } }
            .map { path -> async { gate.withPermit { read(path) } } }.awaitAll().flatten()
    }

    private suspend fun read(path: String): List<MazeEpisode> {
        return try {
            val r = http.newCall(Request.Builder().url("https://api.tvmaze.com/$path").header("User-Agent", "DUCK").build()).awaitResponse()
            withContext(Dispatchers.IO) {
                r.use { resp ->
                    if (!resp.isSuccessful) throw Unreachable("TVmaze answered with error ${resp.code}.")
                    json.decodeFromString(ListSerializer(MazeEpisode.serializer()), readBoundedText(resp.body.byteStream(), 8L shl 20))
                }
            }
        } catch (_: IOException) { throw Unreachable("TVmaze did not answer.")
        } catch (_: SerializationException) { throw Unreachable("TVmaze answered with something DUCK does not understand.") }
    }
}

@Serializable
data class Imported(val seriesId: Long = 0, val movieId: Long = 0, val series: Title? = null, val movie: Title? = null, val episode: Episode? = null, val date: String = "")

/** What was imported last, newest first, one entry for each show or movie. */
suspend fun Api.justAdded(): List<Imported> =
    get<Paged<Imported>>("history?pageSize=60&eventType=3&sortKey=date&sortDirection=descending&" + if (kind == Kind.Sonarr) "includeSeries=true&includeEpisode=true" else "includeMovie=true")
        .records.distinctBy { it.seriesId + it.movieId }.take(20)
