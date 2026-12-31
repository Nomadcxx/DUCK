package io.github.nomadcxx.duck
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** A show from Sonarr or a movie from Radarr. Each fills in the fields it has. */
@Serializable
data class Title(
    val id: Long = 0,
    val title: String = "",
    val sortTitle: String = "",
    val year: Int = 0,
    val overview: String = "",
    val monitored: Boolean = false,
    val status: String = "",
    val hasFile: Boolean = false,
    val isAvailable: Boolean = false,
    val network: String = "",
    val studio: String = "",
    val runtime: Int = 0,
    val tvdbId: Long = 0,
    val tmdbId: Long = 0,
    val remotePoster: String = "",
    val seasons: List<Season> = emptyList(),
    val statistics: Statistics = Statistics(),
    val inCinemas: String = "",
    val digitalRelease: String = "",
    val physicalRelease: String = "",
    val movieFile: MovieFile? = null,
    val added: String = "",
    val nextAiring: String = "",
    val qualityProfileId: Int = 0,
    val seriesType: String = "",
    val minimumAvailability: String = "",
    val tags: List<Int> = emptyList(),
    val path: String = "",
)

@Serializable
data class MovieFile(val id: Long = 0, val quality: Quality = Quality())

@Serializable
data class Season(val seasonNumber: Int, val monitored: Boolean = false, val statistics: Statistics = Statistics())

@Serializable
data class Statistics(val episodeFileCount: Int = 0, val episodeCount: Int = 0, val totalEpisodeCount: Int = 0, val sizeOnDisk: Long = 0) {
    val missing get() = (episodeCount - episodeFileCount).coerceAtLeast(0)
}

@Serializable
data class Episode(
    val id: Long,
    val seriesId: Long = 0,
    val seasonNumber: Int = 0,
    val episodeNumber: Int = 0,
    val title: String = "",
    val airDateUtc: String = "",
    val hasFile: Boolean = false,
    val episodeFileId: Long = 0,
    val monitored: Boolean = false,
    val series: Title? = null,
) {
    val code get() = "S%02dE%02d".format(seasonNumber, episodeNumber)
    val aired get() = airDateUtc.isNotEmpty() && runCatching { Instant.parse(airDateUtc) < Instant.now() }.getOrDefault(false)
}

@Serializable
data class Paged<T>(val totalRecords: Int = 0, val records: List<T> = emptyList())

@Serializable
data class Quality(val quality: Named = Named())

@Serializable
data class Named(val id: Int = 0, val name: String = "")

@Serializable
data class Folder(val path: String, val freeSpace: Long = 0, val accessible: Boolean = true)

@Serializable
data class Release(
    val guid: String,
    val indexerId: Int,
    val title: String = "",
    val indexer: String = "",
    val size: Long = 0,
    val ageHours: Double = 0.0,
    val protocol: String = "",
    val seeders: Int? = null,
    val quality: Quality = Quality(),
    val customFormatScore: Int = 0,
    val qualityWeight: Int = 0,
    val rejected: Boolean = false,
    val rejections: List<String> = emptyList(),
)

@Serializable
data class ArrQueueItem(
    val id: Long,
    val title: String = "",
    val downloadId: String = "",
    val movieId: Long? = null,
    val seriesId: Long? = null,
    val trackedDownloadStatus: String = "",
    val trackedDownloadState: String = "",
    val errorMessage: String = "",
    val statusMessages: List<StatusMessage> = emptyList(),
    val status: String = "",
    val size: Double = 0.0,
    val sizeleft: Double = 0.0,
) {
    val done get() = if (size > 0) (1 - sizeleft / size).toFloat().coerceIn(0f, 1f) else 0f
    fun says(kind: Kind) = when { trackedDownloadState == "importing" -> "Moving into the library"; trackedDownloadState == "importPending" || status == "completed" -> "Waiting for ${kind.label} to import it"; status == "paused" -> "Paused"; status == "queued" || status == "delay" -> "Waiting"; else -> "Downloading ${(done * 100).toInt()}%" }
    val stuck get() = trackedDownloadStatus == "warning" || trackedDownloadStatus == "error"
    val why get() = (listOf(errorMessage) + statusMessages.flatMap { it.messages }).filter { it.isNotBlank() }.distinct().joinToString(" ")
}

@Serializable
data class StatusMessage(val messages: List<String> = emptyList())

@Serializable
data class Grab(val downloadId: String = "", val movieId: Long? = null, val seriesId: Long? = null)

@Serializable
data class Health(val type: String = "", val message: String = "")

@Serializable
data class Disk(val path: String = "", val freeSpace: Long = 0, val totalSpace: Long = 0)

@Serializable
data class ArrStatus(val appName: String = "", val version: String = "")

/** What to look for releases of. */
data class Hunt(val kind: Kind, val label: String, val query: String)

/** Something new found by name, with the whole reply because adding sends it back. */
class Found(val kind: Kind, val title: Title, val raw: JsonObject)

fun Title.externalId(kind: Kind) = if (kind == Kind.Sonarr) tvdbId else tmdbId

val Kind.titles get() = if (this == Kind.Sonarr) "series" else "movie"

suspend fun Api.arrStatus(): ArrStatus = get("system/status")
suspend fun Api.titles(): List<Title> = get<List<Title>>(kind.titles).sortedBy { it.sortTitle }
suspend fun Api.title(id: Long): Title = get("${kind.titles}/$id")
suspend fun Api.episodes(series: Long): List<Episode> = get("episode?seriesId=$series")
suspend fun Api.comingEpisodes(from: LocalDate, to: LocalDate): List<Episode> = get("calendar?start=$from&end=$to&includeSeries=true")
suspend fun Api.comingMovies(from: LocalDate, to: LocalDate): List<Title> = get("calendar?start=$from&end=$to")
suspend fun Api.arrQueue(): List<ArrQueueItem> = get<Paged<ArrQueueItem>>("queue?pageSize=200").records
suspend fun Api.grabs(): List<Grab> = get<Paged<Grab>>("history?pageSize=200&eventType=1&sortKey=date&sortDirection=descending").records
suspend fun Api.health(): List<Health> = get("health")
suspend fun Api.disks(): List<Disk> = get("diskspace")
suspend fun Api.profiles(): List<Named> = get("qualityprofile")
suspend fun Api.folders(): List<Folder> = get("rootfolder")
suspend fun Api.releases(h: Hunt): List<Release> = get("release?${h.query}", slow = true)

suspend fun Api.find(words: String): List<Found> =
    get<JsonArray>("${kind.titles}/lookup?term=${URLEncoder.encode(words, "UTF-8")}", slow = true).filterIsInstance<JsonObject>()
        // One odd entry should not lose the rest.
        .mapNotNull { o -> try { Found(kind, json.decodeFromJsonElement(o), o) } catch (_: SerializationException) { null } }
        .filter { it.title.title.isNotBlank() && it.title.externalId(kind) > 0 }
        .groupBy { it.title.externalId(kind) }.values.map { matches -> matches.maxBy { it.title.id } }

/** A manager can return several matches even for a lookup by id. */
suspend fun Api.findById(id: Long): Found? {
    if (id <= 0) return null
    return find(if (kind == Kind.Sonarr) "tvdb:$id" else "tmdb:$id").find { it.title.externalId(kind) == id }
}

@Serializable
data class Label(val id: Int, val label: String = "")
suspend fun Api.labels(): List<Label> = get<List<Label>>("tag").sortedBy { it.label }

/** The less common choices when adding. The first of each list is the usual one. */
data class Extras(val monitor: String, val type: String = "standard", val seasonFolder: Boolean = true, val available: String = "released", val tags: Set<Int> = emptySet())
val Kind.monitoring get() = if (this == Kind.Sonarr) listOf("all" to "All episodes", "future" to "Future episodes", "missing" to "Missing episodes", "firstSeason" to "First season", "lastSeason" to "Latest season", "pilot" to "Pilot only", "none" to "Nothing")
    else listOf("movieOnly" to "This movie", "movieAndCollection" to "Its whole collection", "none" to "Nothing")
val SERIES_TYPES = listOf("standard" to "Standard", "daily" to "Daily", "anime" to "Anime")
val AVAILABLE = listOf("released" to "Released", "inCinemas" to "In cinemas", "announced" to "Announced")

suspend fun Api.addTitle(f: Found, profile: Int, folder: String, search: Boolean, more: Extras = Extras(kind.monitoring.first().first)): Title {
    val id = f.title.externalId(kind)
    if (kind != f.kind || id <= 0 || f.title.id != 0L) throw Refused(0, "Check this ${kind.one} in your library before adding it.")
    if (profile <= 0 || folder.isBlank()) throw Refused(0, "Choose a quality profile and a root folder.")
    val fields = buildJsonObject {
        put("qualityProfileId", profile)
        put("rootFolderPath", folder)
        put("monitored", more.monitor != "none")
        if (kind == Kind.Sonarr) {
            put("seasonFolder", more.seasonFolder)
            put("seriesType", more.type)
        } else put("minimumAvailability", more.available)
        putJsonArray("tags") { more.tags.forEach { add(JsonPrimitive(it)) } }
        putJsonObject("addOptions") {
            put("monitor", more.monitor)
            put(if (kind == Kind.Sonarr) "searchForMissingEpisodes" else "searchForMovie", search)
        }
    }
    // A path from lookup would override the root folder the person picked.
    val reply = change("POST", kind.titles, JsonObject(f.raw - "path" + fields))
    val added = try { json.decodeFromString<Title>(reply) } catch (_: SerializationException) { null }
    if (added != null && added.id > 0 && added.externalId(kind) == id) return added
    throw Unreachable("${kind.label} did not confirm this ${kind.one}. Check your library before trying again.")
}

/** Uses the bulk editor because it changes only the fields it is given, never the folder. */
suspend fun Api.monitor(id: Long, on: Boolean) = change("PUT", "${kind.titles}/editor", buildJsonObject {
    putJsonArray(if (kind == Kind.Sonarr) "seriesIds" else "movieIds") { add(JsonPrimitive(id)) }
    put("monitored", on)
})

suspend fun Api.monitorEpisodes(ids: List<Long>, on: Boolean) = change("PUT", "episode/monitor", buildJsonObject {
    putJsonArray("episodeIds") { ids.forEach { add(JsonPrimitive(it)) } }
    put("monitored", on)
})

/** Sonarr has no call for one season, so this reads the show and sends it back with only that season changed. */
suspend fun Api.monitorSeason(series: Long, number: Int, on: Boolean) {
    val show = get<JsonObject>("series/$series")
    val seasons = show.getValue("seasons").jsonArray.map { s ->
        s as JsonObject
        if (s.getValue("seasonNumber").jsonPrimitive.int == number) JsonObject(s + ("monitored" to JsonPrimitive(on))) else s
    }
    change("PUT", "series/$series", JsonObject(show + ("seasons" to JsonArray(seasons))))
}

suspend fun Api.searchTitle(id: Long) = command(if (kind == Kind.Sonarr) "SeriesSearch" else "MoviesSearch") {
    if (kind == Kind.Sonarr) put("seriesId", id) else putJsonArray("movieIds") { add(JsonPrimitive(id)) }
}
suspend fun Api.searchSeason(series: Long, number: Int) = command("SeasonSearch") { put("seriesId", series); put("seasonNumber", number) }
suspend fun Api.searchEpisode(id: Long) = command("EpisodeSearch") { putJsonArray("episodeIds") { add(JsonPrimitive(id)) } }
suspend fun Api.refreshTitle(id: Long) = command(if (kind == Kind.Sonarr) "RefreshSeries" else "RefreshMovie") { if (kind == Kind.Sonarr) put("seriesId", id) else putJsonArray("movieIds") { add(JsonPrimitive(id)) } }
suspend fun Api.rss() = command("RssSync") {}
private suspend fun Api.command(name: String, more: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) = change("POST", "command", buildJsonObject { put("name", name); more() })

suspend fun Api.grab(r: Release) = change("POST", "release", body("guid" to r.guid, "indexerId" to r.indexerId))
suspend fun Api.dropFromQueue(id: Long, removeFiles: Boolean, blocklist: Boolean) =
    change("DELETE", "queue/$id?removeFromClient=$removeFiles&blocklist=$blocklist")

/** The day a movie comes out inside a range, and in what form. */
fun Title.outOn(from: LocalDate, to: LocalDate): Pair<LocalDate, String>? =
    listOf(digitalRelease to "Digital", physicalRelease to "Disc", inCinemas to "Cinemas").firstNotNullOfOrNull { (d, how) ->
        runCatching { LocalDate.parse(d.take(10)) }.getOrNull()?.takeIf { it in from..to }?.let { it to how }
    }

/** One line about where a title stands. */
fun Title.says(kind: Kind): String = when {
    kind == Kind.Radarr -> if (hasFile) "On disk" else if (!monitored) "Not monitored" else if (isAvailable) "Missing" else "Not out yet"
    !monitored -> "Not monitored"
    statistics.missing > 0 -> "${statistics.missing} missing"
    statistics.episodeCount == 0 -> "Nothing aired"
    else -> "Complete"
}
fun Title.wanting(kind: Kind) = monitored && if (kind == Kind.Radarr) !hasFile && isAvailable else statistics.missing > 0
fun Title.whole(kind: Kind) = if (kind == Kind.Radarr) hasFile else statistics.episodeCount > 0 && statistics.missing == 0

/** The best release first, as the service would choose: accepted, then score. */
enum class ReleaseOrder(val label: String) { Best("Best"), Size("Size"), Age("Newest"), Seeders("Seeders"), Quality("Quality"), Score("Custom score"), Rejections("Fewest rejections"), Indexer("Indexer") }
fun List<Release>.inOrder(o: ReleaseOrder) = when (o) {
    ReleaseOrder.Best -> sortedWith(compareBy<Release> { it.rejected }.thenByDescending { it.customFormatScore })
    ReleaseOrder.Size -> sortedByDescending { it.size }
    ReleaseOrder.Age -> sortedBy { it.ageHours }
    ReleaseOrder.Seeders -> sortedByDescending { it.seeders ?: -1 }
    ReleaseOrder.Quality -> sortedWith(compareByDescending<Release> { it.qualityWeight }.thenByDescending { it.customFormatScore })
    ReleaseOrder.Score -> sortedByDescending { it.customFormatScore }
    ReleaseOrder.Rejections -> sortedWith(compareBy<Release> { it.rejected }.thenBy { it.rejections.size })
    ReleaseOrder.Indexer -> sortedBy { it.indexer.lowercase() }
}

enum class TitleOrder(val label: String) { Name("Name"), Added("Newest added"), Size("Largest"), Year("Newest release"), Next("Next episode") }
fun List<Title>.inOrder(o: TitleOrder) = when (o) {
    TitleOrder.Name -> this
    TitleOrder.Added -> sortedByDescending { it.added }
    TitleOrder.Size -> sortedByDescending { it.statistics.sizeOnDisk }
    TitleOrder.Year -> sortedByDescending { it.year }
    TitleOrder.Next -> sortedBy { it.nextAiring.ifEmpty { "~" } }
}


/** Episodes and movies that come out between two days. */
suspend fun coming(arrs: List<Api>, from: LocalDate, to: LocalDate, zone: ZoneId = ZoneId.systemDefault()): List<Dated> =
    arrs.flatMap { api ->
        // A day more on each side, because the managers count days in UTC.
        val timeFmt = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(Locale.getDefault())
        if (api.kind == Kind.Sonarr) api.comingEpisodes(from.minusDays(1), to.plusDays(2)).mapNotNull { e ->
            val zoned = runCatching { Instant.parse(e.airDateUtc).atZone(zone) }.getOrNull() ?: return@mapNotNull null
            val day = zoned.toLocalDate().takeIf { it in from..to } ?: return@mapNotNull null
            Dated(day, Place.OfTitle(api.kind, e.seriesId), e.series?.title ?: "Unknown show", "${e.code}  ${e.title}", if (e.hasFile) "On disk" else if (e.aired) "Missing" else "", !e.hasFile && e.aired, zoned.format(timeFmt))
        } else api.comingMovies(from.minusDays(1), to.plusDays(2)).mapNotNull { t ->
            val (day, how) = t.outOn(from, to) ?: return@mapNotNull null
            Dated(day, Place.OfTitle(api.kind, t.id), t.title, how, if (t.hasFile) "On disk" else "")
        }
    }.sortedBy { it.day }

/** Fetches upcoming items concurrently per manager so one offline service never breaks the other's calendar. */
suspend fun comingIsolated(arrs: List<Api>, from: LocalDate, to: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Pair<List<Dated>, List<String>> = coroutineScope {
    val results = arrs.map { api ->
        async {
            try {
                coming(listOf(api), from, to, zone) to null
            } catch (e: Refused) {
                emptyList<Dated>() to (e.message ?: "${api.kind.label} refused the request.")
            } catch (e: Unreachable) {
                emptyList<Dated>() to (e.message ?: "${api.kind.label} did not answer.")
            }
        }
    }.map { it.await() }
    val items = results.flatMap { it.first }.sortedBy { it.day }
    val problems = results.mapNotNull { it.second }
    if (items.isEmpty() && problems.size == arrs.size && problems.isNotEmpty()) {
        throw Unreachable(problems.joinToString(" "))
    }
    items to problems
}
