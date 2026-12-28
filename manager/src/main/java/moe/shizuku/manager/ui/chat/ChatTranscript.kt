package moe.shizuku.manager.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ui.screen.ZukuPicture
import moe.shizuku.manager.ui.screen.ZukuRunControl
import moe.shizuku.manager.zuku.Zuku
import moe.shizuku.manager.zuku.ZukuAccess
import moe.shizuku.manager.zuku.ZukuAi
import moe.shizuku.manager.zuku.ZukuItem

/** A row of the conversation: one thing, or a run of things it did behind one line. */
internal sealed interface ChatEntry {
    val key: String

    data class One(val item: ZukuItem) : ChatEntry {
        override val key get() = "item ${item.id}"
    }

    /** The module it wrote, in the place where it was written last. */
    data class Module(val item: ZukuItem.Did, val module: String) : ChatEntry {
        override val key get() = "module $module"
    }

    data class Folded(val did: List<ZukuItem.Did>) : ChatEntry {
        override val key get() = "folded ${did.first().id}"
    }
}

/** How many of the things it did last stay in sight while it works. */
private const val IN_SIGHT = 3

/**
 * The rows for [items]. To find out how a phone works it takes dozens of small commands, and nobody
 * reads forty of them: they are one line that opens. A module and a no are always in sight.
 */
internal fun chatEntries(items: List<ZukuItem>, working: Boolean): List<ChatEntry> {
    val written = items.filterIsInstance<ZukuItem.Did>().filter { it.action.module != null }.associateBy { it.action.module }
    val entries = ArrayList<ChatEntry>(items.size)
    val run = ArrayList<ZukuItem.Did>()
    fun close(atEnd: Boolean) {
        val inSight = if (atEnd && working) IN_SIGHT else 0
        val folded = run.dropLast(inSight)
        if (folded.size > 1) entries += ChatEntry.Folded(folded) else folded.mapTo(entries, ChatEntry::One)
        run.takeLast(run.size - folded.size).mapTo(entries, ChatEntry::One)
        run.clear()
    }
    items.forEach { item ->
        when {
            item is ZukuItem.Thought && item.ms != 0L && item.text.isBlank() -> Unit
            item is ZukuItem.Did && item.action.module != null && written[item.action.module] === item -> {
                close(false)
                entries += ChatEntry.Module(item, item.action.module)
            }
            item is ZukuItem.Did && item.action.state != ZukuAccess.State.REFUSED -> run += item
            else -> {
                close(false)
                entries += ChatEntry.One(item)
            }
        }
    }
    close(true)
    return entries
}

@Composable
internal fun EntryRow(entry: ChatEntry, ai: ZukuAi, answer: (ZukuItem.End) -> String, onMenu: (String) -> Unit, onModule: (String) -> Unit) {
    when (entry) {
        is ChatEntry.Folded -> FoldedRow(entry.did)
        is ChatEntry.Module -> ModuleRow(entry.module, onModule)
        is ChatEntry.One -> when (val item = entry.item) {
            is ZukuItem.User -> UserRow(item.text, onMenu)
            is ZukuItem.Ai -> Held(item.text, onMenu) { Markdown(item.text, Modifier.fillMaxWidth()) }
            is ZukuItem.Thought -> ThoughtRow(item)
            is ZukuItem.Did -> DidRow(item.action)
            is ZukuItem.Problem -> ProblemRow(item.text)
            is ZukuItem.End -> EndRow(item, ai, answer)
        }
    }
}

@Composable
private fun Held(text: String, onMenu: (String) -> Unit, content: @Composable () -> Unit) {
    val haptics = LocalHapticFeedback.current
    Box(
        Modifier.combinedClickable(
            remember { MutableInteractionSource() }, indication = null, onClick = {},
            onLongClickLabel = stringResource(R.string.zuku_chat_more),
            onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onMenu(text) }
        )
    ) { content() }
}

@Composable
private fun UserRow(text: String, onMenu: (String) -> Unit) {
    val colors = Chat.colors
    val haptics = LocalHapticFeedback.current
    var long by remember { mutableStateOf(false) }
    var whole by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().padding(start = 44.dp, top = 6.dp), contentAlignment = Alignment.CenterEnd) {
        Column(
            Modifier.clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 22.dp, bottomEnd = 6.dp)).background(colors.high)
                .combinedClickable(
                    onClick = { if (long) whole = !whole }, onLongClickLabel = stringResource(R.string.zuku_chat_more),
                    onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onMenu(text) }
                )
                .padding(horizontal = 16.dp, vertical = 11.dp)
        ) {
            Text(
                text, style = ChatType.body, maxLines = if (whole) Int.MAX_VALUE else 14, overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (it.hasVisualOverflow) long = true }
            )
            if (long) Text(
                stringResource(if (whole) R.string.zuku_chat_less else R.string.zuku_chat_whole),
                Modifier.padding(top = 4.dp), style = ChatType.small, color = colors.muted
            )
        }
    }
}

@Composable
private fun ThoughtRow(item: ZukuItem.Thought) {
    val colors = Chat.colors
    val thinking = item.ms == 0L
    var open by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .clickable(remember { MutableInteractionSource() }, indication = null, enabled = item.text.isNotBlank()) { open = !open }
    ) {
        Row(Modifier.padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (thinking) Glimmer(stringResource(R.string.zuku_chat_thinking), ChatType.small, colors.subtle, colors.text)
            else Text(stringResource(R.string.zuku_chat_thought, duration(item.ms.coerceAtLeast(1000))), style = ChatType.small, color = colors.subtle)
            if (item.text.isNotBlank()) Chevron(open)
        }
        // While it thinks the newest line goes by. Afterwards the whole thought is a tap away.
        val newest = remember(item.text) { item.text.trim().lines().lastOrNull { it.isNotBlank() }?.takeLast(140) }
        if (thinking && !open && newest != null) {
            Text(newest, style = ChatType.small, color = colors.subtle, maxLines = 1, overflow = TextOverflow.StartEllipsis)
        }
        Opening(open) {
            Row(Modifier.padding(top = 6.dp).height(IntrinsicSize.Min)) {
                Box(Modifier.width(2.dp).fillMaxHeight().background(colors.line))
                Markdown(item.text.trim(), Modifier.padding(start = 12.dp), colors.subtle)
            }
        }
    }
}

@Composable
private fun Opening(open: Boolean, content: @Composable () -> Unit) =
    AnimatedVisibility(open, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) { content() }

/** One thing it did: in plain words, with the command under it, and what came back behind a tap. */
@Composable
private fun DidRow(action: ZukuAccess.Action) {
    val colors = Chat.colors
    var open by remember { mutableStateOf(false) }
    val state = stringResource(
        when (action.state) {
            ZukuAccess.State.RUNNING -> R.string.zuku_action_running
            ZukuAccess.State.OK -> R.string.zuku_action_ok
            ZukuAccess.State.REFUSED -> R.string.zuku_action_refused
            ZukuAccess.State.STOPPED -> R.string.zuku_action_stopped
            ZukuAccess.State.FAILED -> R.string.zuku_action_failed
        }
    )
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = state) { open = !open }
    ) {
        Row(Modifier.padding(vertical = 2.dp)) {
            Box(Modifier.width(18.dp).height(20.dp), contentAlignment = Alignment.CenterStart) {
                if (action.state == ZukuAccess.State.RUNNING) Pulse(colors.text, 8.dp)
                else Dot(
                    when (action.state) {
                        ZukuAccess.State.OK -> colors.ok
                        ZukuAccess.State.FAILED -> colors.warn
                        ZukuAccess.State.REFUSED -> colors.danger
                        else -> colors.strong
                    }
                )
            }
            Text(action.title, Modifier.weight(1f), style = ChatType.label, maxLines = if (open) 8 else 2, overflow = TextOverflow.Ellipsis)
            if (action.ms > 3000) Text(duration(action.ms), Modifier.padding(start = 8.dp, top = 2.dp), style = ChatType.tiny, color = colors.subtle)
        }
        val detail = action.detail.trim()
        val quiet = action.state == ZukuAccess.State.REFUSED || action.state == ZukuAccess.State.STOPPED
        if (detail.isNotEmpty() || quiet) Under {
            if (quiet) Text(state, style = ChatType.small, color = colors.subtle)
            if (detail.isNotEmpty()) Text(
                if (open) detail else detail.lineSequence().first(), style = ChatType.monoSmall, color = colors.subtle,
                maxLines = if (open) 60 else 1, overflow = TextOverflow.Ellipsis
            )
        }
        Opening(open && action.output.isNotBlank()) {
            Text(
                action.output.trim(),
                Modifier.padding(start = 18.dp, top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.card).padding(12.dp),
                style = ChatType.monoSmall, color = colors.muted, maxLines = 120, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun Under(content: @Composable () -> Unit) = Row(Modifier.padding(start = 3.dp)) {
    Text("⎿", Modifier.width(19.dp), style = ChatType.mono, color = Chat.colors.subtle)
    Column(Modifier.weight(1f)) { content() }
}

@Composable
private fun FoldedRow(did: List<ZukuItem.Did>) {
    val colors = Chat.colors
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { open = !open }.padding(vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            Dot(colors.ok)
            Text(
                pluralStringResource(R.plurals.zuku_chat_steps, did.size, did.size), Modifier.weight(1f, fill = false),
                style = ChatType.label, color = colors.muted
            )
            Chevron(open)
        }
        Opening(open) {
            Column(Modifier.padding(start = 10.dp, top = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                did.forEach { DidRow(it.action) }
            }
        }
    }
}

/** What all of it was for: the module, what state it is in, and the way to read and approve it. */
@Composable
private fun ModuleRow(id: String, onModule: (String) -> Unit) {
    val colors = Chat.colors
    val changes by Zuku.changes.collectAsState()
    var read by remember(id) { mutableStateOf(false) }
    var entry by remember(id) { mutableStateOf<Zuku.Entry?>(null) }
    LaunchedEffect(id, changes) {
        entry = withContext(Dispatchers.IO) { Zuku.get(id) }
        read = true
    }
    val now = entry
    if (now == null) {
        if (read) Text(stringResource(R.string.zuku_missing), style = ChatType.small, color = colors.subtle)
        return
    }
    val module = now.draft ?: now.module
    val waits = now.draft != null || !now.approved
    Column(
        Modifier.fillMaxWidth().clip(CardShape).background(colors.card)
            .border(1.dp, if (waits) colors.accent.copy(alpha = 0.55f) else colors.line, CardShape)
            .clickable { onModule(id) }.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(colors.high), contentAlignment = Alignment.Center) {
                ZukuPicture(module, 26.dp)
            }
            Column(Modifier.weight(1f)) {
                Text(module.name, style = ChatType.head, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    stringResource(if (waits) R.string.zuku_state_review else R.string.zuku_chat_approved),
                    style = ChatType.small, color = if (waits) colors.accent else colors.subtle
                )
            }
            if (!waits) ZukuRunControl(now)
        }
        if (module.description.isNotBlank()) Text(module.description, style = ChatType.small, color = colors.muted, maxLines = 4, overflow = TextOverflow.Ellipsis)
        if (waits) ChatButton(stringResource(R.string.zuku_chat_review), Modifier.fillMaxWidth()) { onModule(id) }
    }
}

@Composable
private fun ProblemRow(text: String) {
    val colors = Chat.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.danger.copy(alpha = 0.10f)).padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        ChatIcon(ChatIcons.warn, tint = colors.danger, size = 18.dp)
        Text(text, Modifier.weight(1f), style = ChatType.small, maxLines = 14, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun EndRow(item: ZukuItem.End, ai: ZukuAi, answer: (ZukuItem.End) -> String) {
    val colors = Chat.colors
    val context = LocalContext.current
    val text = remember(item) { answer(item) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
            Sign(ai, 12.dp, color = colors.subtle)
            Text(
                listOfNotNull(
                    if (item.stopped) stringResource(R.string.zuku_action_stopped)
                    else stringResource(R.string.zuku_chat_worked, item.word, duration(item.ms.coerceAtLeast(1000))),
                    if (item.tokens > 0) stringResource(R.string.zuku_chat_tokens, tokens(item.tokens)) else null
                ).joinToString(" · "),
                style = ChatType.tiny, color = colors.subtle, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        if (text.isNotBlank()) {
            ChatIconButton(ChatIcons.copy, stringResource(R.string.zuku_chat_copy), tint = colors.subtle, size = 17.dp, box = 40.dp) { context.copy(text) }
            ChatIconButton(ChatIcons.share, stringResource(R.string.zuku_chat_share), tint = colors.subtle, size = 17.dp, box = 40.dp) { context.share(text) }
        }
    }
}
