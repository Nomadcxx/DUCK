package io.github.nomadcxx.duck

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import kotlinx.coroutines.launch

/** Three steps: download, unpack, library. A torrent has only the first. The words beside it always say the same thing. */
@Composable
fun TrackBar(t: Track, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Row(modifier.fillMaxWidth().padding(top = 8.dp, bottom = 5.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        (if (t.single) listOf(p.download to 1f) else listOf(p.download to 3f, p.unpack to 1f, p.library to 1f)).forEachIndexed { i, (color, weight) ->
            val part by animateFloatAsState(if (i < t.step) 1f else if (i == t.step) t.fraction else 0f, label = "step")
            Box(Modifier.weight(weight).height(6.dp).clip(RoundedCornerShape(9.dp)).background(p.top)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(part).clip(RoundedCornerShape(9.dp)).background(if (t.failed && i == t.step) p.bad else color))
            }
        }
    }
}

/** A speed in large figures. */
@Composable
fun Speed(bytes: Long) {
    val p = LocalPalette.current
    val (number, unit) = (if (bytes == 0L) "0 MiB" else size(bytes)).split(" ")
    Row(verticalAlignment = Alignment.Bottom) {
        // Tenths only matter while it is slow.
        Text(number.toDoubleOrNull()?.takeIf { it >= 10 }?.let { "${it.toInt()}" } ?: number, color = p.text, style = Type.speed)
        Text("$unit/s", Modifier.padding(start = 4.dp, bottom = 5.dp), p.text2, style = Type.title)
    }
}

/** One line that needs reading, over a list that is otherwise fine. */
@Composable
fun Warn(text: String) {
    val p = LocalPalette.current
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.goldBg).padding(14.dp, 10.dp),
        Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
    ) {
        Icon(Icons.warn, null, Modifier.size(18.dp), p.gold)
        Text(text, Modifier.weight(1f), p.onGold, style = Type.small)
    }
}

@Composable
fun Sparkline(samples: List<Long>, modifier: Modifier = Modifier) {
    val color = LocalPalette.current.download
    Canvas(modifier) {
        if (samples.size < 2) return@Canvas
        val top = maxOf(samples.max(), 1L).toFloat()
        fun at(i: Int) = Offset(size.width * i / (samples.size - 1), size.height * (0.94f - 0.86f * samples[i] / top))
        val line = Path().apply { moveTo(at(0).x, at(0).y); for (i in 1..samples.lastIndex) lineTo(at(i).x, at(i).y) }
        val fill = Path().apply { addPath(line); lineTo(size.width, size.height); lineTo(0f, size.height); close() }
        drawPath(fill, Brush.verticalGradient(listOf(color.copy(alpha = .22f), color.copy(alpha = .04f))))
        drawPath(line, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

private fun tileIcon(category: String): ImageVector {
    val c = category.lowercase()
    return when {
        "tv" in c || "show" in c || "sonarr" in c -> Icons.tv
        "movie" in c || "film" in c || "radarr" in c -> Icons.film
        "audio" in c || "music" in c -> Icons.audio
        "book" in c -> Icons.book
        else -> Icons.box
    }
}

/** Stands in where there is no artwork. */
@Composable
fun Tile(category: String, width: Dp = 46.dp, height: Dp = 60.dp) {
    val p = LocalPalette.current
    Box(Modifier.size(width, height).clip(RoundedCornerShape(10.dp)).background(p.high), Alignment.Center) { Icon(tileIcon(category), null, Modifier.size(width / 2), p.text2) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ItemRow(name: String, category: String, track: Track, left: String, right: String, bad: Boolean = false, art: @Composable () -> Unit = { Tile(category) }, onHold: (() -> Unit)? = null, onOpen: () -> Unit) {
    val p = LocalPalette.current
    val r = ReleaseName.parse(name)
    Row(
        Modifier.fillMaxWidth()
            .combinedClickable(onClickLabel = "Open", onLongClickLabel = if (onHold != null) "Show controls" else null, onLongClick = onHold, onClick = onOpen)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        Arrangement.spacedBy(13.dp), Alignment.CenterVertically,
    ) {
        art()
        Column(Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(r.title, Modifier.weight(1f), p.text, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (r.detail.isNotEmpty()) Text(r.detail, color = p.text2, style = Type.title)
            }
            TrackBar(track)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(left, Modifier.weight(1f), if (bad) p.badText else p.text2, style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(right, color = p.text2, style = Type.small)
            }
        }
    }
}

/** A rounded surface holding rows; [index] of [count] decides which corners are round. */
@Composable
fun GroupedRow(index: Int, count: Int, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalPalette.current
    val top = if (index == 0) 24.dp else 0.dp
    val bottom = if (index == count - 1) 24.dp else 0.dp
    Column(modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(top, top, bottom, bottom)).background(p.low)) {
        if (index > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(p.line))
        content()
    }
}

@Composable
fun Section(title: String, detail: String = "") {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp), Arrangement.SpaceBetween, Alignment.Bottom) {
        Text(title, Modifier.semantics { heading() }, p.text, style = Type.section)
        Text(detail, color = p.text2, style = Type.small)
    }
}

@Composable
fun Pill(text: String, modifier: Modifier = Modifier, main: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val p = LocalPalette.current
    val colors = ButtonDefaults.buttonColors(if (main) p.orange else p.high, if (main) p.onOrange else p.text, p.high.copy(alpha = .45f), p.text2)
    Button(onClick, modifier.heightIn(min = 48.dp), enabled, colors = colors, contentPadding = PaddingValues(20.dp, 12.dp)) { Text(text, style = Type.label, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
}

/** Compact visual icon button that always maintains an accessible >= 48dp touch hit target. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Square(icon: ImageVector, label: String, main: Boolean = false, plain: Boolean = false, size: Dp = 48.dp, onHold: (() -> Unit)? = null, onClick: () -> Unit) {
    val p = LocalPalette.current
    val radius = if (size <= 40.dp) 12.dp else 16.dp
    val iconSize = if (size <= 40.dp) 19.dp else 24.dp
    val touch = maxOf(size, 48.dp)
    Box(
        Modifier.size(touch).clip(RoundedCornerShape(radius))
            .combinedClickable(role = Role.Button, onClickLabel = label, onLongClickLabel = if (onHold != null) "More choices" else null, onLongClick = onHold, onClick = onClick),
        Alignment.Center,
    ) {
        Box(
            Modifier.size(size).clip(RoundedCornerShape(radius)).background(if (main) p.orange else if (plain) Color.Transparent else p.high),
            Alignment.Center,
        ) { Icon(icon, label, Modifier.size(iconSize), tint = if (main) p.onOrange else p.text) }
    }
}

@Composable
fun SheetRow(icon: ImageVector, label: String, value: String = "", danger: Boolean = false, onClick: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(role = Role.Button, onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 6.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (danger) p.bad else p.text2)
        Text(label, Modifier.weight(1f), if (danger) p.badInk else p.text, style = Type.title)
        Text(value, color = p.text2, style = Type.small)
    }
}

/** One of a few choices side by side. Keeps a >= 48dp touch target even when visually slim. */
@Composable
fun Chip(
    text: String,
    on: Boolean,
    modifier: Modifier = Modifier,
    tight: Boolean = false,
    slim: Boolean = false,
    role: Role = Role.RadioButton,
    pick: () -> Unit,
) {
    val p = LocalPalette.current
    val visualHeight = if (slim) 36.dp else 48.dp
    val radius = if (slim) 11.dp else 14.dp
    val hPad = when {
        tight && slim -> 6.dp
        tight -> 4.dp
        slim -> 12.dp
        else -> 16.dp
    }
    val textStyle = if (slim) Type.label.copy(fontSize = 13.sp, lineHeight = 17.sp) else Type.label
    val interactive = when (role) {
        Role.RadioButton -> Modifier.selectable(on, role = role, onClick = pick)
        Role.Checkbox -> Modifier.toggleable(on, role = role) { pick() }
        else -> Modifier.clickable(role = role, onClick = pick)
    }
    Box(
        modifier
            .heightIn(min = 48.dp)
            .then(interactive)
            .padding(vertical = if (slim) 6.dp else 0.dp)
            .heightIn(min = visualHeight)
            .clip(RoundedCornerShape(radius))
            .background(if (on) p.tint else p.high)
            .padding(horizontal = hPad, vertical = 4.dp),
        Alignment.Center,
    ) {
        Text(
            text,
            color = if (on) p.onTint else p.text2,
            style = textStyle,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Something that can be on or off beside others, such as a tag. */
@Composable
fun Toggle(text: String, on: Boolean, change: () -> Unit) = FilterChip(on, change, { Text(text, style = Type.label) }, Modifier.heightIn(min = 48.dp), shape = MaterialTheme.shapes.small, leadingIcon = if (on) ({ Icon(Icons.check, null, Modifier.size(18.dp)) }) else null)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Flow(content: @Composable () -> Unit) = FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) { content() }

/** A titled set of choices, one of which is on. Values are what the service calls them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Picks(title: String, choices: List<Pair<String, String>>, on: String, pick: (String) -> Unit) {
    Text(title, Modifier.padding(start = 6.dp, top = 14.dp, bottom = 8.dp).semantics { heading() }, LocalPalette.current.text, style = Type.section)
    FlowRow(Modifier.fillMaxWidth().selectableGroup(), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) { choices.forEach { (value, text) -> Chip(text, value == on) { pick(value) } } }
}

/** One of a list of choices. */
@Composable
fun Choice(text: String, on: Boolean, detail: String = "", pick: () -> Unit) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).selectable(on, role = Role.RadioButton, onClick = pick).heightIn(min = 48.dp).padding(horizontal = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        RadioButton(on, null)
        Text(text, Modifier.weight(1f), p.text, style = Type.body)
        Text(detail, color = p.text2, style = Type.small)
    }
}

@Composable
fun Tick(text: String, on: Boolean, change: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox, onValueChange = change).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
) { Checkbox(on, null); Text(text, Modifier.padding(start = 12.dp), style = Type.body) }

/** A page's top line: back, a title, and what can be done with it. */
@Composable
fun PageTop(m: DuckModel, title: String, of: Kind? = null, actions: @Composable RowScope.() -> Unit = {}) = Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
    Square(Icons.back, "Back", plain = true, size = 40.dp) { m.back() }
    if (of != null) Mark(of, 28.dp)
    Text(title, Modifier.weight(1f).padding(horizontal = 6.dp).semantics { heading() }, LocalPalette.current.text, style = Type.heading.copy(fontSize = 20.sp, lineHeight = 25.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    actions()
}

/** The poster of a show or movie, or a plain tile when there is none. */
@Composable
fun Cover(m: DuckModel, of: Place.OfTitle?, category: String, width: Dp = 46.dp, height: Dp = 66.dp) {
    val api = of?.let { m.api(it.kind) }
    val at = of?.let { api?.picture("mediacover/${it.id}/poster-${if (width > 60.dp) 500 else 250}.jpg") }
    // The link's route is read so the picture is asked for again once the service has been found.
    if (at == null || m.links[of.kind]?.route == null) { Tile(category, width, height); return }
    Poster(at.first, at.second, "${of.kind}/${api?.hostKey.orEmpty()}/${of.id}/${width > 60.dp}", category, Modifier.size(width, height))
}

/** [key] holds the headers for it and goes only to the service itself; pictures from elsewhere are asked for without one. */
@Composable
fun Poster(url: String, key: Map<String, String>?, name: String, category: String, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val context = LocalContext.current
    val request = remember(url, name, key) {
        ImageRequest.Builder(context).data(url).memoryCacheKey(name).diskCacheKey(name)
            .apply { if (key != null) httpHeaders(NetworkHeaders.Builder().apply { key.forEach { (n, v) -> set(n, v) } }.build()) }.build()
    }
    var shown by remember(request) { mutableStateOf(false) }
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(p.high), Alignment.Center) {
        if (!shown) Icon(tileIcon(category), null, Modifier.size(24.dp), p.text2)
        if (url.isNotEmpty()) AsyncImage(request, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, onSuccess = { shown = true })
    }
}

/** A page with its title's own picture behind the top, faded so the words over it stay readable. */
@Composable
fun Behind(url: String, key: Map<String, String>?, name: String, content: @Composable ColumnScope.() -> Unit) = Box(Modifier.fillMaxSize()) {
    val p = LocalPalette.current
    val context = LocalContext.current
    if (url.isNotEmpty()) Box(Modifier.fillMaxWidth().height(280.dp).clearAndSetSemantics {}) {
        val request = remember(url, name, key) {
            ImageRequest.Builder(context).data(url).memoryCacheKey(name).diskCacheKey(name).apply { if (key != null) httpHeaders(NetworkHeaders.Builder().apply { key.forEach { (n, v) -> set(n, v) } }.build()) }.build()
        }
        AsyncImage(request, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to p.bg.copy(alpha = .68f), .3f to p.bg.copy(alpha = .82f), 1f to p.bg)))
    }
    Column(Modifier.fillMaxSize(), content = content)
}

/** Pull down to read again. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Pull(read: suspend () -> Unit, content: @Composable BoxScope.() -> Unit) {
    val scope = rememberCoroutineScope()
    var reading by remember { mutableStateOf(false) }
    PullToRefreshBox(reading, { scope.launch { reading = true; try { read() } finally { reading = false } } }, Modifier.fillMaxSize(), content = content)
}

/** Something read when a page opens. */
class Loaded<T>(val value: T?, val problem: String?, val again: () -> Unit)

/** What a page has read, kept while another page is open over it, so going back shows it at once. */
class PageMemory {
    val id = next++
    private val slots = HashMap<Any, Pair<List<Any?>, Any>>()
    /** What was kept in [slot], if it was read for the same [keys]. */
    fun get(slot: Any, keys: List<Any?> = emptyList()) = slots[slot]?.takeIf { it.first == keys }?.second
    fun put(slot: Any, value: Any, keys: List<Any?> = emptyList()) { slots[slot] = keys to value }
    // Starts at the clock, so an id never matches one Android saved before the app was closed.
    private companion object { var next = System.currentTimeMillis() }
}
val LocalPageMemory = staticCompositionLocalOf<PageMemory?> { null }

/** Reads something for a page. Coming back to the page shows what it had and reads it again, unless it is [slow] to get. */
@Composable
fun <T : Any> load(vararg keys: Any?, slow: Boolean = false, block: suspend () -> T?): Loaded<T> {
    val memory = LocalPageMemory.current
    val slot = currentCompositeKeyHashCode
    var round by remember { mutableIntStateOf(0) }
    @Suppress("UNCHECKED_CAST")
    var value by remember(*keys) { mutableStateOf(memory?.get(slot, keys.toList()) as T?) }
    var problem by remember(*keys) { mutableStateOf<String?>(null) }
    var readRound by remember(*keys) { mutableIntStateOf(round) }
    LaunchedEffect(*keys, round) {
        if (slow && value != null && readRound == round) return@LaunchedEffect
        readRound = round
        problem = null
        problem = attempt { value = block()?.also { memory?.put(slot, it, keys.toList()) } }
    }
    return Loaded(value, problem) { round++ }
}

/** Says a page is still loading, or why it could not. */
@Composable
fun Waiting(l: Loaded<*>, text: String) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().padding(32.dp, 48.dp), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
        if (l.problem == null) CircularProgressIndicator(color = p.orange)
        Text(l.problem ?: text, color = p.text2, style = Type.body)
        if (l.problem != null) Pill("Try again", main = true, onClick = l.again)
    }
}
