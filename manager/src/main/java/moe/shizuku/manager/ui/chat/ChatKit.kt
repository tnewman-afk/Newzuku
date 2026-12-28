package moe.shizuku.manager.ui.chat

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.shizuku.manager.R
import moe.shizuku.manager.ui.component.televisionTextInput

internal val Pill = RoundedCornerShape(50)
internal val CardShape = RoundedCornerShape(18.dp)
internal val FieldShape = RoundedCornerShape(16.dp)

@Composable
internal fun ChatIcon(icon: ImageVector, modifier: Modifier = Modifier, tint: Color = Chat.colors.text, size: Dp = 22.dp) =
    Icon(icon, contentDescription = null, modifier = modifier.size(size), tint = tint)

@Composable
internal fun ChatIconButton(
    icon: ImageVector, label: String, modifier: Modifier = Modifier, tint: Color = Chat.colors.text,
    size: Dp = 22.dp, box: Dp = 46.dp, fill: Color = Color.Transparent, enabled: Boolean = true, onClick: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    Box(
        modifier.size(box).clip(CircleShape).background(fill)
            .clickable(enabled = enabled, role = Role.Button) {
                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                onClick()
            }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) { ChatIcon(icon, tint = if (enabled) tint else tint.copy(alpha = 0.35f), size = size) }
}

internal enum class Fill { FULL, QUIET, DANGER }

@Composable
internal fun ChatButton(
    text: String, modifier: Modifier = Modifier, fill: Fill = Fill.FULL, icon: ImageVector? = null,
    enabled: Boolean = true, tall: Boolean = true, onClick: () -> Unit
) {
    val colors = Chat.colors
    val haptics = LocalHapticFeedback.current
    val back = when (fill) {
        Fill.FULL -> colors.text
        Fill.QUIET -> colors.high
        Fill.DANGER -> colors.danger
    }
    val front = if (fill == Fill.QUIET) colors.text else colors.page
    Row(
        modifier.heightIn(min = if (tall) 48.dp else 38.dp).clip(Pill)
            .background(if (enabled) back else back.copy(alpha = 0.35f))
            .clickable(enabled = enabled, role = Role.Button) {
                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                onClick()
            }
            .padding(horizontal = if (tall) 20.dp else 15.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        icon?.let { ChatIcon(it, tint = front, size = 18.dp) }
        Text(text, style = ChatType.label, color = front, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun Dot(color: Color, size: Dp = 8.dp, modifier: Modifier = Modifier) =
    Box(modifier.size(size).clip(CircleShape).background(color))

@Composable
internal fun Line(inset: Dp = 0.dp) =
    Box(Modifier.fillMaxWidth().padding(start = inset).height(1.dp).background(Chat.colors.line))

@Composable
internal fun Chevron(open: Boolean, modifier: Modifier = Modifier) {
    val turn by animateFloatAsState(if (open) 90f else 0f, label = "chevron")
    ChatIcon(ChatIcons.right, modifier.rotate(turn), Chat.colors.subtle, 15.dp)
}

/** Something that goes on, for as long as nobody knows how long. */
@Composable
internal fun Spinner(modifier: Modifier = Modifier, color: Color = Chat.colors.muted, width: Dp = 2.dp) {
    val turn = loop(900)
    Canvas(modifier) {
        val stroke = width.toPx()
        drawArc(
            color, -90f + turn.value * 360, 100f, useCenter = false, topLeft = Offset(stroke / 2, stroke / 2),
            size = Size(size.width - stroke, size.height - stroke), style = Stroke(stroke, cap = StrokeCap.Round)
        )
    }
}

/** A few choices side by side. */
@Composable
internal fun <T> Segments(options: List<T>, chosen: T, label: (T) -> String, onPick: (T) -> Unit) {
    val colors = Chat.colors
    val haptics = LocalHapticFeedback.current
    BoxWithConstraints(Modifier.fillMaxWidth().height(44.dp).clip(Pill).background(colors.raised).padding(3.dp)) {
        val width = maxWidth / options.size
        val at by animateDpAsState(
            width * options.indexOf(chosen).coerceAtLeast(0), spring(dampingRatio = 0.82f, stiffness = 520f), label = "segment"
        )
        Box(Modifier.offset(x = at).width(width).fillMaxHeight().clip(Pill).background(colors.strong))
        Row {
            options.forEach { option ->
                Box(
                    Modifier.width(width).fillMaxHeight().clip(Pill)
                        .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Tab) {
                            if (option != chosen) {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                onPick(option)
                            }
                        }
                        .semantics { selected = option == chosen },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        label(option), style = ChatType.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (option == chosen) colors.text else colors.muted
                    )
                }
            }
        }
    }
}

/** A row of a sheet or of the sidebar. */
@Composable
internal fun ChatRow(
    title: String, modifier: Modifier = Modifier, icon: ImageVector? = null, about: String? = null,
    tint: Color = Chat.colors.text, checked: Boolean = false, onClick: () -> Unit
) {
    val colors = Chat.colors
    Row(
        modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 54.dp).padding(horizontal = 22.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(15.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        icon?.let { ChatIcon(it, tint = if (tint == colors.text) colors.muted else tint, size = 21.dp) }
        Column(Modifier.weight(1f)) {
            Text(title, style = ChatType.label, color = tint, maxLines = 2, overflow = TextOverflow.Ellipsis)
            about?.let { Text(it, Modifier.padding(top = 2.dp), style = ChatType.small, color = colors.subtle) }
        }
        if (checked) ChatIcon(ChatIcons.check, tint = colors.accent, size = 19.dp)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatSheet(onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val colors = Chat.colors
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.card, contentColor = colors.text,
        scrimColor = Color.Black.copy(alpha = if (colors.dark) 0.6f else 0.35f),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = { Box(Modifier.padding(top = 10.dp, bottom = 6.dp).size(36.dp, 4.dp).clip(Pill).background(colors.strong)) }
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 12.dp),
            content = content
        )
    }
}

@Composable
internal fun ChatConfirm(title: String, body: String, action: String, onClose: () -> Unit, onYes: () -> Unit) = ChatSheet(onClose) {
    Column(Modifier.padding(horizontal = 22.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, style = ChatType.title)
        Text(body, style = ChatType.body, color = Chat.colors.muted)
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ChatButton(stringResource(android.R.string.cancel), Modifier.weight(1f), Fill.QUIET, onClick = onClose)
            ChatButton(action, Modifier.weight(1f), Fill.DANGER) { onClose(); onYes() }
        }
    }
}

@Composable
internal fun ChatField(
    value: TextFieldValue, hint: String, modifier: Modifier = Modifier, icon: ImageVector? = null,
    style: TextStyle = ChatType.body, onChange: (TextFieldValue) -> Unit
) {
    val colors = Chat.colors
    Row(
        modifier.fillMaxWidth().clip(FieldShape).background(colors.raised).padding(horizontal = 14.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        icon?.let { ChatIcon(it, tint = colors.subtle, size = 18.dp) }
        BasicTextField(
            value, onChange, Modifier.weight(1f).televisionTextInput(FieldShape),
            textStyle = style.copy(color = colors.text), cursorBrush = SolidColor(colors.accent), singleLine = true,
            decorationBox = { inner ->
                Box {
                    if (value.text.isEmpty()) Text(hint, style = style, color = colors.subtle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    inner()
                }
            }
        )
        if (value.text.isNotEmpty() && icon != null) {
            val clear = stringResource(R.string.zuku_chat_clear)
            ChatIcon(
                ChatIcons.x, Modifier.clip(CircleShape).clickable { onChange(TextFieldValue()) }.semantics { contentDescription = clear },
                colors.subtle, 18.dp
            )
        }
    }
}
