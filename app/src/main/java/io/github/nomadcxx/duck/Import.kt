package io.github.nomadcxx.duck

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.net.URLEncoder

/** A finished file a manager could not place by itself. Quality and languages go back exactly as they came. */
@Serializable
data class Candidate(
    val path: String = "", val relativePath: String = "", val folderName: String = "", val size: Long = 0, val series: Title? = null, val movie: Title? = null,
    val episodes: List<Episode> = emptyList(), val quality: JsonElement? = null, val languages: JsonElement? = null, val releaseGroup: String? = null,
    val downloadId: String? = null, val indexerFlags: Int = 0, val releaseType: String? = null, val rejections: List<Rejection> = emptyList(),
)
@Serializable data class Rejection(val reason: String = "")

suspend fun Api.candidates(download: String): List<Candidate> = get("manualimport?downloadId=${URLEncoder.encode(download, "UTF-8")}&filterExistingFiles=false", slow = true)

/** What goes where: a file with its movie, or with its show and episodes. */
class Placed(val file: Candidate, val title: Long, val episodes: List<Long>)

suspend fun Api.importByHand(list: List<Placed>) = change("POST", "command", buildJsonObject {
    put("name", "ManualImport"); put("importMode", "auto")
    putJsonArray("files") { list.forEach { x -> add(buildJsonObject {
        val f = x.file
        put("path", f.path); put("folderName", f.folderName)
        if (kind == Kind.Sonarr) { put("seriesId", x.title); putJsonArray("episodeIds") { x.episodes.forEach { add(JsonPrimitive(it)) } }; f.releaseType?.let { put("releaseType", it) } } else put("movieId", x.title)
        f.quality?.let { put("quality", it) }; f.languages?.let { put("languages", it) }
        put("releaseGroup", f.releaseGroup.orEmpty()); put("downloadId", f.downloadId.orEmpty()); put("indexerFlags", f.indexerFlags)
    }) } }
})

@Composable
fun ImportPage(m: DuckModel, kind: Kind, item: ArrQueueItem) {
    val p = LocalPalette.current
    val api = m.api(kind)
    val read = load(kind, item.downloadId) { api?.candidates(item.downloadId) }
    val title = if (kind == Kind.Sonarr) item.seriesId else item.movieId
    val episodes = load(kind, title) { if (kind == Kind.Sonarr && title != null) api?.episodes(title) else emptyList() }
    // What the person chose, by path. An empty choice leaves the file out.
    val chosen = remember { mutableStateMapOf<String, List<Long>>() }
    val out = remember { mutableStateMapOf<String, Boolean>() }
    var asking by remember { mutableStateOf<Candidate?>(null) }
    fun owner(c: Candidate) = (if (kind == Kind.Sonarr) c.series?.id else c.movie?.id)?.takeIf { it > 0 } ?: title
    fun parts(c: Candidate) = chosen[c.path] ?: c.episodes.map { it.id }
    fun ready(c: Candidate) = owner(c) != null && (kind == Kind.Radarr || parts(c).isNotEmpty())
    PageTop(m, "Import by hand", kind)
    val all = read.value
    if (all == null) { Waiting(read, "Looking at the files"); return }
    if (all.isEmpty()) { Empty("No files found", "${kind.label} sees nothing to import for this download."); return }
    // A sample or an extra is refused by the manager, so it starts unticked.
    fun on(c: Candidate) = ready(c) && !(out[c.path] ?: c.rejections.any { "sample" in it.reason.lowercase() })
    val going = all.filter { on(it) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { Text(ReleaseName.parse(item.title).title, Modifier.padding(20.dp, 4.dp, 20.dp, 10.dp), p.text, style = Type.heading) }
        itemsIndexed(all, { _, c -> c.path }) { n, c ->
            GroupedRow(n, all.size) {
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { if (kind == Kind.Sonarr) asking = c else if (ready(c)) out[c.path] = on(c) }.padding(14.dp, 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Checkbox(on(c), { out[c.path] = !it }, enabled = ready(c))
                    Column(Modifier.weight(1f)) {
                        Text(c.relativePath.ifEmpty { c.path }.substringAfterLast('/'), color = p.text, style = Type.body, maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
                        val known = episodes.value.orEmpty() + c.episodes
                        val where = if (kind == Kind.Radarr) c.movie?.title ?: if (title != null) "The movie it was fetched for" else "" else parts(c).mapNotNull { id -> known.find { it.id == id }?.code }.joinToString()
                        Text(if (where.isEmpty()) if (owner(c) == null) "${kind.label} does not know the title" else "Tap to choose the episode" else "$where, ${size(c.size)}", color = if (where.isEmpty()) p.badText else p.text2, style = Type.small)
                        c.rejections.forEach { Text(it.reason, color = p.badText, style = Type.small) }
                    }
                }
            }
        }
        item { Pill(if (going.isEmpty()) "Choose what to import" else "Import ${count(going.size)}", Modifier.padding(16.dp, 14.dp).fillMaxWidth(), main = true, enabled = going.isNotEmpty() && !m.busy) {
            m.act(kind, "${kind.label} is importing ${count(going.size)}", after = { if (m.stack.lastOrNull() is Place.Import) m.back() }) { importByHand(going.map { Placed(it, owner(it)!!, parts(it)) }) }
        } }
    }
    asking?.let { c -> Sheet({ asking = null }) {
        SheetTitle("Which episode is it?")
        Pill("Done", Modifier.fillMaxWidth().padding(bottom = 8.dp), main = true) { asking = null }
        val named = ReleaseName.parse(item.title).detail
        val list = episodes.value
        if (list == null) Waiting(episodes, "Reading the episodes")
        else if (list.isEmpty()) Text("Sonarr does not know which show this is. Import it on Sonarr's own page.", Modifier.padding(6.dp), p.text2, style = Type.body)
        else list.sortedWith(compareByDescending<Episode> { it.code == named }.thenByDescending { it.seasonNumber }.thenByDescending { it.episodeNumber }).forEach { e ->
            // Several can be picked, for a file with more than one episode.
            Tick("${e.code}  ${e.title}", e.id in parts(c)) { yes -> chosen[c.path] = if (yes) parts(c) + e.id else parts(c) - e.id; out[c.path] = false }
        }
    } }
}
