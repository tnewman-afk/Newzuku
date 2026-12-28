package moe.shizuku.manager.ui.chat

import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.sp
import moe.shizuku.manager.R
import moe.shizuku.manager.zuku.ZukuAi

/**
 * The colours of the chat.
 *
 * They are made from the theme of the app and not beside it, so the chat is black where the app is
 * black, light where it is light, and has the accent somebody chose. What is its own is how the
 * layers are told apart: by a little more of the text's colour each, and not by a tint.
 */
@Immutable
data class ChatColors(
    val dark: Boolean,
    val page: Color,
    /** A block on the page, a field to type in, and something that is chosen, each a step up. */
    val card: Color,
    val raised: Color,
    val high: Color,
    val line: Color,
    val strong: Color,
    val text: Color,
    val muted: Color,
    val subtle: Color,
    val accent: Color,
    val ok: Color,
    val warn: Color,
    val danger: Color,
    val clay: Color
) {
    fun of(ai: ZukuAi): Color = if (ai == ZukuAi.CLAUDE) clay else accent
}

private fun chatColors(page: Color, text: Color, muted: Color, accent: Color, danger: Color): ChatColors {
    val dark = page.luminance() < 0.5f
    fun step(inDark: Float, inLight: Float) = text.copy(alpha = if (dark) inDark else inLight).compositeOver(page)
    return ChatColors(
        dark = dark,
        page = page,
        card = step(0.065f, 0.03f),
        raised = step(0.10f, 0.055f),
        high = step(0.145f, 0.09f),
        line = step(0.135f, 0.11f),
        strong = step(0.24f, 0.22f),
        text = text,
        muted = muted.copy(alpha = 0.92f).compositeOver(page),
        subtle = text.copy(alpha = if (dark) 0.56f else 0.60f).compositeOver(page),
        accent = accent,
        ok = if (dark) Color(0xFF5BB974) else Color(0xFF2C7A45),
        warn = if (dark) Color(0xFFF2B866) else Color(0xFF8F5B00),
        danger = danger,
        clay = if (dark) Color(0xFFD97757) else Color(0xFFB4532F)
    )
}

private val LocalChatColors = staticCompositionLocalOf { chatColors(Color.Black, Color.White, Color.LightGray, Color.White, Color.Red) }

internal object Chat {
    val colors: ChatColors
        @Composable @ReadOnlyComposable get() = LocalChatColors.current
}

/** Puts [content] in the chat's colours and type, on top of the app's theme. */
@Composable
internal fun ChatTheme(content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val colors = remember(scheme) {
        chatColors(scheme.background, scheme.onBackground, scheme.onSurfaceVariant, scheme.primary, scheme.error)
    }
    CompositionLocalProvider(
        LocalChatColors provides colors,
        LocalContentColor provides colors.text,
        // Without a colour: the app's own buttons are used in here too, and bring theirs.
        LocalTextStyle provides ChatType.body,
        LocalTextSelectionColors provides TextSelectionColors(colors.accent, colors.accent.copy(alpha = 0.3f)),
        content = content
    )
}

@OptIn(ExperimentalTextApi::class)
private fun family(font: Int, vararg weights: Int) = FontFamily(
    weights.map { Font(font, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it))) }
)

internal object ChatType {
    private val sans = family(R.font.geist, 400, 500, 600)
    val code = family(R.font.geist_mono, 400, 500)

    private fun style(size: Double, line: Double, weight: Int = 400, family: FontFamily = sans, spacing: Double = 0.0) = TextStyle(
        fontFamily = family,
        fontWeight = FontWeight(weight),
        fontSize = size.sp,
        lineHeight = line.sp,
        letterSpacing = spacing.sp,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
        platformStyle = PlatformTextStyle(includeFontPadding = false),
        // Code reads from the left in every language, and an answer the way of the language it is in.
        textDirection = if (family === code) TextDirection.Ltr else TextDirection.Content
    )

    val hero = style(28.0, 34.0, 600, spacing = -0.7)
    val title = style(20.0, 26.0, 600, spacing = -0.3)
    val head = style(16.0, 22.0, 600, spacing = -0.1)
    val body = style(15.5, 24.0)
    val label = style(14.5, 20.0, 500)
    val small = style(13.0, 18.0)
    val tiny = style(12.0, 16.0, 500)
    val mono = style(13.0, 19.0, family = code)
    val monoSmall = style(12.0, 17.0, family = code)
}
