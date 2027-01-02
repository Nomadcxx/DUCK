package io.github.nomadcxx.duck

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest

/** A service's own mark. Most are drawn for a dark background, so they keep NZBduck's dark tile in both themes. */
@Composable
fun Mark(kind: Kind, size: Dp = 44.dp) {
    val picture = painterResource(when (kind) {
        Kind.NZBduck -> R.drawable.mark_nzbduck
        Kind.Sonarr -> R.drawable.mark_sonarr
        Kind.Radarr -> R.drawable.mark_radarr
        Kind.QBittorrent -> R.drawable.mark_qbittorrent
        Kind.Plex2Jellyfin -> R.drawable.mark_p2j
    })
    // NZBduck's mark is a tile already.
    if (kind == Kind.NZBduck) { Image(picture, null, Modifier.size(size)); return }
    Box(Modifier.size(size).clip(RoundedCornerShape(size * .28f)).background(Color(0xFF252A34)), Alignment.Center) { Image(picture, null, Modifier.size(size * .72f)) }
}

/** A service's mark and name together. Sonarr and qBittorrent publish no wordmark, so theirs are set in DUCK's type. */
@Composable
fun Lockup(kind: Kind, modifier: Modifier = Modifier, height: Dp = 44.dp) {
    val p = LocalPalette.current
    Row(modifier.height(height).clearAndSetSemantics { contentDescription = kind.label }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        // Radarr's wordmark has its mark inside it.
        if (kind == Kind.Radarr) { Image(painterResource(if (p === Obsidian) R.drawable.word_radarr_dark else R.drawable.word_radarr), null, Modifier.height(height)); return@Row }
        Mark(kind, height)
        when (kind) {
            Kind.NZBduck -> Text(buildAnnotatedString { withStyle(SpanStyle(p.wordmark)) { append("NZB") }; append("duck") }, color = p.text, style = Type.wordmark)
            Kind.Plex2Jellyfin -> Image(painterResource(R.drawable.word_p2j), null, Modifier.height(height * .42f), colorFilter = ColorFilter.tint(p.text))
            else -> Text(kind.label, color = p.text, style = Type.wordmark)
        }
    }
}

private val Spectrum = listOf(Color(0xFF38BDF8), Color(0xFFA78BFA), Color(0xFFF97316), Color(0xFF10B981), Color(0xFF38BDF8))

/** NZBduck's signature colours, as a ring. They turn only while something downloads, and not at all when the phone asks for less motion. */
@Composable
fun Modifier.spectrumRing(moving: Boolean): Modifier {
    val turn = if (moving) rememberInfiniteTransition(label = "spectrum").animateFloat(0f, 360f, infiniteRepeatable(tween(5000, easing = LinearEasing)), label = "turn") else null
    return drawWithCache {
        val edge = 2.5.dp.toPx()
        val brush = Brush.sweepGradient(Spectrum)
        val ring = Path().apply {
            fillType = PathFillType.EvenOdd
            addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(size.minDimension / 2)))
            addRoundRect(RoundRect(edge, edge, size.width - edge, size.height - edge, CornerRadius(size.minDimension / 2 - edge)))
        }
        onDrawBehind { clipPath(ring) { rotate(turn?.value ?: 0f) { drawCircle(brush, size.maxDimension) } } }
    }
}

/** The address of the cover that lights the top of Home. */
class Glow { var url by mutableStateOf("") }
val LocalGlow = staticCompositionLocalOf<Glow?> { null }

/** Lights the top of Home with this cover for as long as the banner showing it is on screen. */
@Composable
fun Lights(url: String) {
    val glow = LocalGlow.current ?: return
    DisposableEffect(url) {
        glow.url = url
        onDispose { if (glow.url == url) glow.url = "" }
    }
}

@Composable
fun CoverGlow(url: String) = Crossfade(url, Modifier.clearAndSetSemantics {}, tween(700), label = "glow") { at ->
    if (at.isEmpty()) return@Crossfade
    val p = LocalPalette.current
    val context = LocalContext.current
    Box(Modifier.fillMaxWidth().height(360.dp)) {
        // Tiny, as only its colours are wanted.
        val request = remember(at) { ImageRequest.Builder(context).data(at).diskCacheKey(at).memoryCacheKey("glow:$at").size(64).build() }
        AsyncImage(request, null, Modifier.fillMaxSize().blur(56.dp), contentScale = ContentScale.Crop, alpha = if (p === Obsidian) .5f else .22f)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, 1f to p.bg)))
    }
}
