package io.github.nomadcxx.duck

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.TimeUnit

@Serializable data class TmdbPage(val page: Int = 1, @SerialName("total_pages") val pages: Int = 1, val results: List<TmdbTitle> = emptyList())

/** A movie or a show in a TMDB list. Movies fill in title, shows fill in name. */
@Serializable
data class TmdbTitle(
    val id: Long = 0, val title: String = "", val name: String = "", val overview: String = "", @SerialName("poster_path") val poster: String = "", @SerialName("backdrop_path") val backdrop: String = "",
    @SerialName("release_date") val released: String = "", @SerialName("first_air_date") val aired: String = "", @SerialName("vote_average") val rating: Double = 0.0,
    @SerialName("media_type") val type: String = "", val popularity: Double = 0.0,
)

@Serializable data class TmdbNames(val genres: List<TmdbName> = emptyList())
@Serializable data class TmdbName(val id: Long = 0, val name: String = "")
@Serializable data class TmdbProviders(val results: List<TmdbProvider> = emptyList())
@Serializable data class TmdbProvider(@SerialName("provider_id") val id: Long = 0, @SerialName("provider_name") val name: String = "", @SerialName("display_priorities") val order: Map<String, Int> = emptyMap())
@Serializable data class TmdbPerson(val id: Long = 0, val name: String = "", val character: String = "", @SerialName("profile_path") val photo: String = "")
@Serializable data class TmdbCredits(val cast: List<TmdbPerson> = emptyList())
@Serializable data class TmdbVideo(val site: String = "", val type: String = "", val key: String = "")
@Serializable data class TmdbVideos(val results: List<TmdbVideo> = emptyList())
@Serializable data class TmdbIds(@SerialName("tvdb_id") val tvdb: Long = 0)
@Serializable data class TmdbRegion(val flatrate: List<TmdbProvider> = emptyList())
@Serializable data class TmdbWatch(val results: Map<String, TmdbRegion> = emptyMap())

@Serializable
data class TmdbDetail(
    val runtime: Int = 0, @SerialName("episode_run_time") val episodeRuntime: List<Int> = emptyList(), val genres: List<TmdbName> = emptyList(),
    val networks: List<TmdbName> = emptyList(), @SerialName("production_companies") val studios: List<TmdbName> = emptyList(),
    val credits: TmdbCredits = TmdbCredits(), val videos: TmdbVideos = TmdbVideos(), val recommendations: TmdbPage = TmdbPage(),
    @SerialName("external_ids") val ids: TmdbIds = TmdbIds(), @SerialName("watch/providers") val watch: TmdbWatch = TmdbWatch(),
) {
    val trailer get() = videos.results.filter { it.site == "YouTube" }.let { v -> v.find { it.type == "Trailer" } ?: v.firstOrNull() }?.key.orEmpty()
}

@Serializable data class TmdbWork(val name: String = "", val biography: String = "", @SerialName("combined_credits") val credits: TmdbWorks = TmdbWorks())
@Serializable data class TmdbWorks(val cast: List<TmdbTitle> = emptyList())

private val Kind.tmdb get() = if (this == Kind.Sonarr) "tv" else "movie"

fun TmdbTitle.pick(kind: Kind) = Pick(
    kind, 0, title.ifEmpty { name }, released.ifEmpty { aired }.take(4).toIntOrNull() ?: 0, overview, tmdbPicture(poster, "w342"), rating, emptyList(), "", 0, tmdb = id, backdrop = tmdbPicture(backdrop, "w780"),
)
fun tmdbPicture(path: String, size: String) = if (path.isEmpty()) "" else "https://image.tmdb.org/t/p/$size$path"

/** TMDB's lists, asked with the owner's own key. It is told nothing about the library. */
class Tmdb(private val key: String, private val base: HttpUrl = "https://api.themoviedb.org/3/".toHttpUrl(), private val region: String = Locale.getDefault().country.ifEmpty { "US" }) {
    private val http = SharedHttp.base.newBuilder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()

    suspend fun check() { read<TmdbNames>("genre/movie/list") }
    suspend fun page(path: String, kind: Kind, page: Int): Pair<List<Pick>, Boolean> = read<TmdbPage>("$path${if ('?' in path) '&' else '?'}page=$page").let { r ->
        r.results.filter { it.poster.isNotEmpty() }.map { it.pick(kind) } to (r.page < minOf(r.pages, 500))
    }
    suspend fun genres(kind: Kind) = read<TmdbNames>("genre/${kind.tmdb}/list").genres
    suspend fun providers(kind: Kind) = read<TmdbProviders>("watch/providers/${kind.tmdb}?watch_region=$region").results.sortedBy { it.order[region] ?: Int.MAX_VALUE }.take(16)
    suspend fun detail(kind: Kind, id: Long): TmdbDetail = read("${kind.tmdb}/$id?append_to_response=credits,videos,recommendations,external_ids,watch/providers")
    suspend fun person(id: Long): TmdbWork = read("person/$id?append_to_response=combined_credits")
    fun streaming(d: TmdbDetail) = d.watch.results[region]?.flatrate.orEmpty().map { it.name }.distinct()

    /** The rows of the Home tab as name, kind and list. */
    fun shelves(today: LocalDate) = listOf(
        Triple("Trending movies", Kind.Radarr, "trending/movie/week"),
        Triple("Trending shows", Kind.Sonarr, "trending/tv/week"),
        Triple("Popular movies", Kind.Radarr, "movie/popular?region=$region"),
        Triple("Popular shows", Kind.Sonarr, "discover/tv?sort_by=popularity.desc&without_genres=10763,10767"),
        Triple("Most anticipated movies", Kind.Radarr, "discover/movie?sort_by=popularity.desc&primary_release_date.gte=${today.plusDays(1)}&primary_release_date.lte=${today.plusYears(1)}"),
        Triple("New shows", Kind.Sonarr, "discover/tv?sort_by=popularity.desc&without_genres=10763,10767&first_air_date.gte=${today.minusDays(60)}&first_air_date.lte=$today"),
        Triple("Most anticipated shows", Kind.Sonarr, "discover/tv?sort_by=popularity.desc&first_air_date.gte=${today.plusDays(1)}&first_air_date.lte=${today.plusYears(1)}"),
        Triple("Top rated movies", Kind.Radarr, "movie/top_rated"),
        Triple("Top rated shows", Kind.Sonarr, "tv/top_rated"),
    )
    fun ofGenre(kind: Kind, id: Long) = "discover/${kind.tmdb}?sort_by=popularity.desc&with_genres=$id"
    fun streamingOn(kind: Kind, id: Long) = "discover/${kind.tmdb}?sort_by=popularity.desc&watch_region=$region&with_watch_monetization_types=flatrate&with_watch_providers=$id"

    private suspend inline fun <reified T> read(path: String): T {
        val url = base.resolve(path)!!.newBuilder()
        val request = Request.Builder()
        // TMDB hands out two kinds of key: a short one for the address and a long one for a header.
        if (key.length > 40) request.header("Authorization", "Bearer $key") else url.addQueryParameter("api_key", key)
        return try {
            val r = http.newCall(request.url(url.build()).build()).awaitResponse()
            withContext(Dispatchers.IO) {
                r.use { resp ->
                    if (resp.code == 401) throw Refused(401, "TMDB did not accept the key.")
                    if (!resp.isSuccessful) throw Unreachable("TMDB answered with error ${resp.code}.")
                    json.decodeFromString<T>(readBoundedText(resp.body.byteStream(), 8L shl 20))
                }
            }
        } catch (_: IOException) { throw Unreachable("TMDB did not answer.")
        } catch (_: SerializationException) { throw Unreachable("TMDB answered with something DUCK does not understand.") }
    }
}
