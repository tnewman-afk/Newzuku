package moe.shizuku.manager.ui.chat

import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay
import moe.shizuku.manager.R
import moe.shizuku.manager.zuku.ZukuAi
import moe.shizuku.manager.zuku.ZukuTalk

/** Whether things should keep still: the phone's animations are off, or it is saving battery. */
@Composable
private fun calm(): Boolean {
    val context = LocalContext.current
    return remember {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f ||
            context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
    }
}

/**
 * 0 to 1, over and over, in about 22 steps a second. On a 120 Hz screen an ordinary animation would
 * draw 120 times for the same effect. Waiting for a frame first means that it stands still while
 * nobody can see it. Read it only while drawing, and nothing around it is made again.
 */
@Composable
internal fun loop(ms: Int, back: Boolean = false): State<Float> {
    val at = remember { mutableFloatStateOf(0.5f) }
    val still = calm()
    LaunchedEffect(ms, back) {
        while (!still) {
            withFrameMillis { now ->
                val part = now % (if (back) ms * 2 else ms) / ms.toFloat()
                at.floatValue = if (part > 1f) 2f - part else part
            }
            delay(45)
        }
    }
    return at
}

/** A dot that breathes. */
@Composable
internal fun Pulse(color: Color, size: Dp, low: Float = 0.25f, ms: Int = 650) {
    val at = loop(ms, back = true)
    Canvas(Modifier.size(size)) { drawCircle(color.copy(alpha = low + (0.95f - low) * at.value)) }
}

/** Text with a light passing over it. The light is painted on the finished text, which is laid out once. */
@Composable
internal fun Glimmer(text: String, style: TextStyle, base: Color, bright: Color, modifier: Modifier = Modifier) {
    val at = loop(1900)
    Text(
        text,
        modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
            drawContent()
            val x = (at.value * 1.8f - 0.4f) * size.width
            val reach = size.width * 0.22f
            drawRect(
                Brush.linearGradient(listOf(base, bright, base), Offset(x - reach, 0f), Offset(x + reach, 0f)),
                blendMode = BlendMode.SrcIn
            )
        },
        style = style, color = base, maxLines = 1, overflow = TextOverflow.Ellipsis
    )
}

/** Claude Code's star, drawn: it grows from a dot to a flower and back. */
@Composable
internal fun Star(color: Color, size: Dp = 16.dp, moving: Boolean = true) {
    var frame by remember { mutableIntStateOf(if (moving) 0 else 4) }
    val still = calm()
    LaunchedEffect(moving) {
        while (moving && !still) {
            withFrameMillis { }
            delay(120)
            frame = (frame + 1) % 12
        }
    }
    val shape = if (frame < 6) frame else 11 - frame
    Canvas(Modifier.size(size)) {
        val radius = this.size.minDimension / 2
        if (shape == 0) {
            drawCircle(color, radius * 0.2f)
            return@Canvas
        }
        val spokes = SPOKES[shape]
        val width = WIDTH[shape] * radius
        repeat(spokes) { index ->
            val angle = index * 2 * PI / spokes - PI / 2
            val way = Offset(cos(angle).toFloat(), sin(angle).toFloat())
            drawLine(color, center + way * (radius * 0.1f), center + way * (radius * REACH[shape] - width / 2), width, StrokeCap.Round)
        }
    }
}

private val SPOKES = intArrayOf(0, 4, 8, 6, 6, 8)
private val REACH = floatArrayOf(0f, 0.62f, 0.74f, 0.88f, 0.96f, 0.9f)
private val WIDTH = floatArrayOf(0f, 0.16f, 0.13f, 0.17f, 0.24f, 0.25f)

/** The sign of an AI: moving while it works. */
@Composable
internal fun Sign(ai: ZukuAi, size: Dp = 16.dp, moving: Boolean = false, color: Color = Chat.colors.of(ai)) {
    when {
        ai == ZukuAi.CLAUDE -> Star(color, size, moving)
        moving -> Box(Modifier.size(size), contentAlignment = Alignment.Center) { Pulse(color, size * 0.55f, ms = 700) }
        else -> Box(Modifier.size(size), contentAlignment = Alignment.Center) { Dot(color, size * 0.5f) }
    }
}

/** A new word is decoded letter by letter. */
@Composable
private fun decoded(word: String): String {
    var shown by remember { mutableStateOf(word) }
    val still = calm()
    LaunchedEffect(word) {
        if (!still) for (length in 0..word.length) {
            shown = word.take(length) + buildString { repeat(minOf(2, word.length - length)) { append(NOISE.random()) } }
            delay(26)
        }
        shown = word
    }
    return shown
}

private const val NOISE = "░▒▓<>/*+=#"

/** How long ago [since] was, counted while somebody can see it. */
@Composable
private fun elapsed(since: Long): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(since) {
        while (true) {
            withFrameMillis { }
            now = System.currentTimeMillis()
            delay(1005 - (now - since).mod(1000L))
        }
    }
    return (now - since).coerceAtLeast(0)
}

/** The line at the end of the conversation while the AI works, as in its own terminal app. */
@Composable
internal fun Working(ai: ZukuAi, work: ZukuTalk.Work, modifier: Modifier = Modifier) {
    val colors = Chat.colors
    val ms = elapsed(work.began)
    val word = if (work.stopping) stringResource(R.string.zuku_chat_stopping) else work.word
    val base = if (ai == ZukuAi.CLAUDE) colors.clay else colors.muted
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
        Sign(ai, 17.dp, moving = true)
        Glimmer(decoded(word) + "…", ChatType.label, base, if (colors.dark && ai == ZukuAi.CLAUDE) Color(0xFFFFD9C7) else colors.text)
        Text(
            listOfNotNull(
                if (ms >= 1000) duration(ms) else null,
                if (work.tokens > 0) stringResource(R.string.zuku_chat_tokens, tokens(work.tokens)) else null
            ).joinToString(" · "),
            Modifier.weight(1f), style = ChatType.small, color = colors.subtle, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
    }
}

internal fun tokens(count: Long): String = when {
    count < 1000 -> "$count"
    count < 100_000 -> String.format(Locale.ROOT, "%.1fk", count / 1000.0).replace(".0k", "k")
    else -> "${count / 1000}k"
}

internal fun duration(ms: Long): String {
    val seconds = ms / 1000
    return when {
        seconds < 60 -> "${seconds}s"
        seconds < 3600 -> "${seconds / 60}m ${seconds % 60}s"
        else -> "${seconds / 3600}h ${seconds % 3600 / 60}m"
    }
}
