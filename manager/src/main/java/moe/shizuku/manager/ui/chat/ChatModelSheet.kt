package moe.shizuku.manager.ui.chat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import moe.shizuku.manager.R
import moe.shizuku.manager.zuku.ZukuAccess
import moe.shizuku.manager.zuku.ZukuAi
import moe.shizuku.manager.zuku.ZukuAiSetup
import moe.shizuku.manager.zuku.ZukuChat
import moe.shizuku.manager.zuku.ZukuChoice
import moe.shizuku.manager.zuku.ZukuHand
import moe.shizuku.manager.zuku.ZukuModel

@Composable
internal fun effortName(effort: String): String = when (effort) {
    "" -> stringResource(R.string.zuku_effort_default)
    "minimal" -> stringResource(R.string.zuku_effort_minimal)
    "low" -> stringResource(R.string.zuku_effort_low)
    "medium" -> stringResource(R.string.zuku_effort_medium)
    "high" -> stringResource(R.string.zuku_effort_high)
    "xhigh" -> stringResource(R.string.zuku_effort_xhigh)
    "max" -> stringResource(R.string.zuku_effort_max)
    else -> effort.replaceFirstChar { it.uppercase() }
}

@Composable
private fun effortSays(effort: String, ai: ZukuAi): String = when (effort) {
    "" -> stringResource(R.string.zuku_chat_effort_default, ai.label)
    "minimal", "low" -> stringResource(R.string.zuku_chat_effort_low)
    "medium" -> stringResource(R.string.zuku_chat_effort_medium)
    "high" -> stringResource(R.string.zuku_chat_effort_high)
    else -> stringResource(R.string.zuku_chat_effort_max)
}

/** The chosen model's name, for where there is room for a word or two. */
@Composable
internal fun modelName(state: ZukuAiSetup.State): String =
    state.models.firstOrNull { it.id == state.choice.model }?.label
        ?: state.choice.label.ifEmpty { state.choice.model }.ifEmpty { stringResource(R.string.zuku_model_default) }

/** Which AI, which of its models, and how hard it thinks. [onAi] is there while another one can still be chosen. */
@Composable
internal fun ModelSheet(ai: ZukuAi, onClose: () -> Unit, onAi: ((ZukuAi) -> Unit)? = null) = ChatSheet(onClose) {
    val colors = Chat.colors
    val haptics = LocalHapticFeedback.current
    val states by ZukuAiSetup.state.collectAsState()
    val state = states.getValue(ai)
    LaunchedEffect(ai) { ZukuAiSetup.loadModels(ai) }
    // Which others there are to choose from is not known until each has been asked.
    LaunchedEffect(Unit) { if (onAi != null) ZukuAi.entries.filterNot { states.getValue(it).checked }.forEach { ZukuAiSetup.check(it) } }
    val choose = { model: ZukuModel? ->
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        // A level the new model does not have would be refused by it, so it goes back to the default.
        val efforts = (model ?: state.models.firstOrNull { it.isDefault })?.efforts.orEmpty()
        ZukuAiSetup.choose(ai, ZukuChoice(model?.id.orEmpty(), state.choice.effort.takeIf { it in efforts }.orEmpty(), model?.label.orEmpty()))
    }
    Column(Modifier.padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        val ready = ZukuAi.entries.filter { states.getValue(it).ready || it == ai }
        if (onAi != null && ready.size > 1) Segments(ready, ai, { it.label }, onAi)
        if (state.efforts.isNotEmpty()) Effort(state.efforts, state.choice.effort, state.model?.effort.orEmpty(), ai) {
            ZukuAiSetup.choose(ai, state.choice.copy(effort = it))
        }
        Column(Modifier.clip(CardShape).background(colors.raised)) {
            ModelRow(stringResource(R.string.zuku_model_default), stringResource(R.string.zuku_model_default_body, ai.maker), state.choice.model.isEmpty()) { choose(null) }
            state.models.filter { it.id != "default" }.forEach { model ->
                Line(16.dp)
                ModelRow(model.label, model.about, state.choice.model == model.id) { choose(model) }
            }
            if (state.loadingModels) Row(
                Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                Spinner(Modifier.size(16.dp))
                Text(stringResource(R.string.zuku_ai_checking), style = ChatType.small, color = colors.muted)
            } else if (state.models.isEmpty()) {
                Text(stringResource(R.string.zuku_model_none), Modifier.padding(16.dp), style = ChatType.small, color = colors.muted)
            }
        }
    }
}

@Composable
private fun ModelRow(name: String, about: String, chosen: Boolean, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
) {
    val colors = Chat.colors
    Column(Modifier.weight(1f)) {
        Text(name, style = ChatType.label, color = if (chosen) colors.text else colors.muted)
        if (about.isNotBlank()) Text(about, style = ChatType.small, color = colors.subtle)
    }
    if (chosen) ChatIcon(ChatIcons.check, tint = colors.accent, size = 19.dp)
}

/**
 * Slides between faster and smarter. It clicks into each level and warms up towards the top. While
 * nobody chose one the knob is pale and stands where the model does, or in the middle when it does
 * not say.
 */
@Composable
private fun Effort(levels: List<String>, chosen: String, own: String, ai: ZukuAi, onPick: (String) -> Unit) {
    val colors = Chat.colors
    val haptics = LocalHapticFeedback.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val last = levels.lastIndex
    val start = levels.indexOf(chosen.ifEmpty { own }).takeIf { it >= 0 } ?: (levels.size / 2)
    var at by remember(chosen, levels) { mutableIntStateOf(start) }
    var touched by remember(chosen, levels) { mutableStateOf(chosen.isNotEmpty()) }
    val level = if (touched) levels[at] else ""
    val part by animateFloatAsState(if (last > 0) at / last.toFloat() else 1f, spring(dampingRatio = 0.72f, stiffness = 480f), label = "knob")
    val heat by animateColorAsState(if (touched && at == last) colors.clay else colors.accent, label = "heat")
    val pick by rememberUpdatedState(onPick)
    val name = effortName(level)
    val title = stringResource(R.string.zuku_effort)
    Column(Modifier.fillMaxWidth().clip(CardShape).background(colors.raised).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            AnimatedContent(
                level, Modifier.weight(1f),
                transitionSpec = {
                    val way = if (levels.indexOf(targetState) > levels.indexOf(initialState)) 1 else -1
                    (slideInVertically { it / 2 * way } + fadeIn()) togetherWith (slideOutVertically { -it / 2 * way } + fadeOut())
                },
                label = "effort"
            ) { shown ->
                Column {
                    Text(effortName(shown), style = ChatType.title)
                    Text(effortSays(shown, ai), style = ChatType.small, color = colors.subtle)
                }
            }
            if (touched) Text(
                stringResource(R.string.zuku_effort_default),
                Modifier.clip(Pill).clickable { onPick("") }.padding(horizontal = 10.dp, vertical = 5.dp),
                style = ChatType.small, color = colors.accent
            )
        }
        Canvas(
            Modifier.fillMaxWidth().height(44.dp).graphicsLayer { scaleX = if (rtl) -1f else 1f }
                .semantics {
                    contentDescription = title
                    stateDescription = name
                    progressBarRangeInfo = ProgressBarRangeInfo(at.toFloat(), 0f..last.toFloat(), (last - 1).coerceAtLeast(0))
                    setProgress { value ->
                        at = value.roundToInt().coerceIn(0, last)
                        pick(levels[at])
                        true
                    }
                }
                .pointerInput(levels) {
                    fun set(x: Float) {
                        val edge = 22.dp.toPx()
                        val to = ((x - edge) / (size.width - 2 * edge) * last).roundToInt().coerceIn(0, last)
                        if (to != at || !touched) {
                            at = to
                            touched = true
                            haptics.performHapticFeedback(if (to == last) HapticFeedbackType.Confirm else HapticFeedbackType.SegmentTick)
                        }
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        set(down.position.x)
                        horizontalDrag(down.id) { it.consume(); set(it.position.x) }
                        pick(levels[at])
                    }
                }
        ) {
            val radius = size.height / 2
            val span = size.width - 2 * radius
            val knob = radius + span * part
            drawRoundRect(colors.high, cornerRadius = CornerRadius(radius))
            if (touched) drawRoundRect(
                Brush.horizontalGradient(listOf(colors.accent.copy(alpha = 0.25f), heat), 0f, knob + radius),
                size = Size(knob + radius, size.height), cornerRadius = CornerRadius(radius)
            )
            for (index in 0..last) {
                val x = radius + span * (if (last > 0) index / last.toFloat() else 1f)
                if (kotlin.math.abs(x - knob) > radius * 0.8f) {
                    drawCircle(if (touched && x < knob) colors.page.copy(alpha = 0.4f) else colors.subtle.copy(alpha = 0.6f), 2.6.dp.toPx(), Offset(x, radius))
                }
            }
            drawCircle(if (touched) colors.text else colors.strong, radius - 5.dp.toPx(), Offset(knob, radius))
        }
        Row {
            Text(stringResource(R.string.zuku_chat_faster), Modifier.weight(1f), style = ChatType.tiny, color = colors.subtle)
            Text(stringResource(R.string.zuku_chat_smarter), style = ChatType.tiny, color = colors.subtle)
        }
    }
}

/** Whether it asks before it does something. Giving more is for a person to do: see ZukuHand. */
@Composable
internal fun AccessSheet(full: Boolean, onClose: () -> Unit, onChange: (Boolean) -> Unit) = ChatSheet(onClose) {
    Text(stringResource(R.string.zuku_ai_may), Modifier.padding(horizontal = 22.dp, vertical = 8.dp), style = ChatType.head)
    val context = LocalContext.current
    val hand = remember { ZukuHand() }
    ChatRow(
        stringResource(R.string.zuku_chat_full), hand.modifier, ChatIcons.warn, stringResource(R.string.zuku_full_on),
        tint = Chat.colors.warn, checked = full
    ) {
        val change = { onChange(true); onClose() }
        if (!full && (ZukuAccess.busy || ZukuChat.state.value.working)) hand.only(context, change) else change()
    }
    ChatRow(stringResource(R.string.zuku_chat_asks), icon = ChatIcons.shield, about = stringResource(R.string.zuku_full_off), checked = !full) {
        onChange(false)
        onClose()
    }
    Text(stringResource(R.string.zuku_full_note), Modifier.padding(horizontal = 22.dp, vertical = 10.dp), style = ChatType.small, color = Chat.colors.subtle)
}
