package io.github.nomadcxx.duck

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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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

/** NZBduck's signature line. It glides only while something downloads, and not at all when the phone asks for less motion. */
@Composable
fun SpectrumLine(moving: Boolean) {
    val shift = if (moving) rememberInfiniteTransition(label = "spectrum").animateFloat(0f, 1f, infiniteRepeatable(tween(5000, easing = LinearEasing)), label = "shift") else null
    Box(Modifier.fillMaxWidth().height(2.dp).drawBehind {
        val from = -(shift?.value ?: 0f) * size.width
        drawRect(Brush.linearGradient(Spectrum, Offset(from, 0f), Offset(from + size.width, 0f), TileMode.Repeated))
    })
}
