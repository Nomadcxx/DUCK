package io.github.nomadcxx.duck

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder

@Serializable
data class Torrent(
    val hash: String,
    val name: String = "",
    val state: String = "",
    val category: String = "",
    val tags: String = "",
    val progress: Double = 0.0,
    val dlspeed: Long = 0,
    val upspeed: Long = 0,
    val eta: Long = 0,
    val size: Long = 0,
    @SerialName("amount_left") val left: Long = 0,
    @SerialName("num_seeds") val seeds: Int = 0,
    @SerialName("added_on") val addedOn: Long = 0,
    val ratio: Double = 0.0,
    @SerialName("save_path") val folder: String = "",
    @SerialName("magnet_uri") val magnet: String = "",
    @SerialName("force_start") val forced: Boolean = false,
    @SerialName("dl_limit") val limit: Long = 0,
    @SerialName("up_limit") val upLimit: Long = 0,
    @SerialName("seq_dl") val inOrder: Boolean = false,
) {
    // "paused" is what versions before 5 call "stopped".
    val stopped get() = state.startsWith("stopped") || state.startsWith("paused")
    val done get() = progress >= 1.0
    val tagged get() = tags.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    val broken get() = state == "error" || state == "missingFiles"
    val seeding get() = done && !stopped && !broken
}

fun Torrent.says(): String = when {
    state == "error" -> "Stopped by an error"
    state == "missingFiles" -> "Its files are missing"
    stopped -> if (done) "Finished" else "Paused at ${(progress * 100).toInt()}%"
    state == "metaDL" || state == "forcedMetaDL" -> "Finding its details"
    state.startsWith("checking") -> "Checking files"
    state == "moving" -> "Moving files"
    state.startsWith("queued") -> if (done) "Waiting to seed" else "Waiting"
    done -> if (upspeed > 0) "Seeding at ${size(upspeed)}/s" else "Seeding"
    state == "stalledDL" -> "No one is sending, ${(progress * 100).toInt()}%"
    else -> "Downloading ${(progress * 100).toInt()}%"
}
fun Torrent.track() = Track(0, if (done) 1f else progress.toFloat(), broken, single = true)

fun filterTorrents(all: List<Torrent>, filter: String, group: String, query: String, order: String): List<Torrent> {
    val terms = query.trim().split(' ').filter { it.isNotEmpty() }
    return all.filter { t -> terms.all { t.name.contains(it, true) } }
        .filter {
            (group.isEmpty() || it.category == group || group in it.tagged) && when (filter) {
                "Downloading" -> !it.done && !it.stopped && !it.broken
                "Seeding" -> it.seeding
                "Finished" -> it.done && !it.broken
                "Paused" -> it.stopped && !it.broken
                "Broken" -> it.broken
                else -> true
            }
        }
        .let { list ->
            when (order) {
                "Name" -> list.sortedBy { it.name.lowercase() }
                "Largest" -> list.sortedByDescending { it.size }
                "Progress" -> list.sortedBy { it.progress }
                "Ratio" -> list.sortedByDescending { it.ratio }
                "Speed" -> list.sortedByDescending { it.dlspeed + it.upspeed }
                else -> list
            }
        }
}

suspend fun Api.version(): String = text("app/version")
suspend fun Api.torrents(filter: String = "all", sort: String = "added_on", limit: Int = 0): List<Torrent> = get("torrents/info?filter=$filter&sort=$sort&reverse=true" + if (limit > 0) "&limit=$limit" else "")
suspend fun Api.torrentCategories(): List<String> = get<JsonObject>("torrents/categories").keys.sorted()
suspend fun Api.torrent(action: String, t: Torrent, vararg more: Pair<String, String>) { form("torrents/$action", "hashes" to t.hash, *more) }

suspend fun Api.torrentTags(): List<String> = get<List<String>>("torrents/tags").sorted()

/** qBittorrent makes a category or tag it does not have yet. */
suspend fun Api.addTorrent(link: String, files: List<Taken>, name: String, category: String, tags: Set<String>, paused: Boolean) {
    val b = MultipartBody.Builder().setType(MultipartBody.FORM)
    files.forEach { b.addFormDataPart("torrents", it.name, it.data.toRequestBody("application/x-bittorrent".toMediaType())) }
    if (files.isEmpty()) b.addFormDataPart("urls", link)
    if (name.isNotBlank() && files.size < 2) b.addFormDataPart("rename", name)
    if (category.isNotEmpty()) b.addFormDataPart("category", category)
    if (tags.isNotEmpty()) b.addFormDataPart("tags", tags.joinToString(","))
    // "paused" is what versions before 5 call "stopped".
    if (paused) { b.addFormDataPart("stopped", "true"); b.addFormDataPart("paused", "true") }
    val said = write("POST", "torrents/add", b.build())
    fun number(field: String) = Regex("\"$field\":(\\d+)").find(said)?.groupValues?.get(1)?.toInt()
    // qBittorrent can answer 200 and still not have added it.
    if (said == "Fails." || number("success_count") == 0 && number("pending_count") == 0) throw Refused(400, "qBittorrent did not add that. It may already have it.")
    number("failure_count")?.let { if (it > 0) throw Refused(400, if (files.size > 1) "$it of ${files.size} torrents were not added. qBittorrent may already have them." else "qBittorrent did not add that. It may already have it.") }
}

@Serializable
data class DaemonStatus(val state: String = "", val version: String = "", @SerialName("uptime_seconds") val uptime: Long = 0)

@Serializable
data class Tasks(val tasks: List<Task> = emptyList(), val counts: Map<String, Int> = emptyMap())

@Serializable
data class Task(
    val id: Long,
    val kind: String = "",
    val status: String = "",
    val attempts: Int = 0,
    @SerialName("last_error") val error: String = "",
    val payload: JsonObject? = null,
) {
    val what get() = when (kind) {
        "cross_volume_duplicate", "consolidate_duplicate" -> "Duplicate copies"
        "provider_identity_duplicate" -> "Two names for one title"
        "year_mismatch" -> "Year does not match"
        "polluted_name" -> "Untidy folder name"
        "subdir_mismatch" -> "Folder does not match"
        "series_consolidate" -> "Show spread over drives"
        else -> kind.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
    /** Names and folders from the task, so a person can tell what it is about. */
    val about get() = payload.orEmpty().values.filterIsInstance<JsonPrimitive>().filter { it.isString && it.content.isNotBlank() }.map { it.content }.distinct().take(4)
}

@Serializable
data class Traces(val items: List<Trace> = emptyList())

@Serializable
data class Trace(
    val id: Long,
    @SerialName("source_filename") val file: String = "",
    @SerialName("event_at") val at: String = "",
    @SerialName("target_path") val target: String = "",
    val outcome: String = "",
    val error: String = "",
)

@Serializable
data class HeldFiles(val entries: List<HeldFile>? = null)

/** A file Plex2Jellyfin failed on and will try again. */
@Serializable
data class HeldFile(val path: String = "", val failures: Int = 0, @SerialName("last_error") val error: String = "", @SerialName("defer_until") val until: String = "")

suspend fun Api.heldFiles(): List<HeldFile> = get<HeldFiles>("deferred").entries.orEmpty()
suspend fun Api.daemon(): DaemonStatus = get("daemon/status")
suspend fun Api.tasks(status: String): Tasks = get("housekeeping/tasks?status=$status&limit=50")
suspend fun Api.task(action: String, t: Task) = change("POST", "housekeeping/tasks/${t.id}/$action")
suspend fun Api.trace(words: String): List<Trace> = get<Traces>("files/trace?limit=30&q=${URLEncoder.encode(words, "UTF-8")}").items
