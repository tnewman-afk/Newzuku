package moe.shizuku.manager.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.util.Calendar
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.zuku.ZukuAccess
import moe.shizuku.manager.zuku.ZukuAi
import moe.shizuku.manager.zuku.ZukuChat
import moe.shizuku.manager.zuku.ZukuThread
import moe.shizuku.manager.zuku.ZukuThreads

/** The conversation slides aside for the list of them. A swipe anywhere on it opens the list too. */
@Composable
internal fun Drawer(open: Boolean, active: Boolean, onOpen: (Boolean) -> Unit, sidebar: @Composable () -> Unit, content: @Composable () -> Unit) {
    val colors = Chat.colors
    val focus = LocalFocusManager.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val way = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.page)) {
        val width = minOf(maxWidth * 0.84f, 360.dp)
        val px = with(LocalDensity.current) { width.toPx() }
        // The spring may not go past open or shut: a corner smaller than nothing ends the app.
        val at = remember { Animatable(if (open) 1f else 0f).apply { updateBounds(0f, 1f) } }
        val motion = spring<Float>(dampingRatio = 0.92f, stiffness = 420f)
        LaunchedEffect(open) {
            if (open) focus.clearFocus()
            at.animateTo(if (open) 1f else 0f, motion)
        }
        val drag = Modifier.draggable(
            rememberDraggableState { by -> scope.launch { at.snapTo((at.value + by * way / px).coerceIn(0f, 1f)) } },
            Orientation.Horizontal,
            onDragStopped = { speed ->
                val to = if (abs(speed) > 700) speed * way > 0 else at.value > 0.45f
                if (to != open) haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
                onOpen(to)
                at.animateTo(if (to) 1f else 0f, motion, speed * way / px)
            }
        )
        Box(Modifier.fillMaxSize().then(drag)) {
            val shown = at.value > 0f
            if (shown) Box(
                Modifier.width(width).fillMaxHeight().graphicsLayer {
                    translationX = -(1 - at.value) * px * 0.22f * way
                    alpha = 0.35f + 0.65f * at.value
                }
            ) { sidebar() }
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    translationX = at.value * px * way
                    shape = RoundedCornerShape(30.dp.toPx() * at.value)
                    clip = shown
                }.background(colors.page)
            ) {
                content()
                if (shown) Box(
                    Modifier.fillMaxSize().graphicsLayer { alpha = at.value }.background(colors.text.copy(alpha = 0.10f))
                        .clickable(remember { MutableInteractionSource() }, indication = null, enabled = open) { onOpen(false) }
                        .clearAndSetSemantics { }
                )
            }
        }
        BackHandler(enabled = active && open) { onOpen(false) }
    }
}

private enum class Age(val title: Int) {
    TODAY(R.string.zuku_chat_today), YESTERDAY(R.string.zuku_chat_yesterday), WEEK(R.string.zuku_chat_week),
    MONTH(R.string.zuku_chat_month), OLDER(R.string.zuku_chat_older)
}

/** By the days of the calendar: at one in the morning, an hour ago can be yesterday. */
private fun ages(now: Long): (Long) -> Age {
    fun midnight(daysAgo: Int) = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_YEAR, -daysAgo)
    }.timeInMillis
    val today = midnight(0)
    val yesterday = midnight(1)
    val week = midnight(7)
    val month = midnight(30)
    return { at ->
        when {
            at >= today -> Age.TODAY
            at >= yesterday -> Age.YESTERDAY
            at >= week -> Age.WEEK
            at >= month -> Age.MONTH
            else -> Age.OLDER
        }
    }
}

/** Every conversation there is. */
@Composable
internal fun Sidebar(active: Boolean, onClose: () -> Unit, onNew: () -> Unit, onLeave: () -> Unit, onSetup: () -> Unit) {
    val colors = Chat.colors
    val known by ZukuThreads.list.collectAsState()
    val state by ZukuChat.state.collectAsState()
    val asked by ZukuAccess.pending.collectAsState()
    var typed by remember { mutableStateOf(TextFieldValue()) }
    val words = typed.text
    var found by remember { mutableStateOf<List<Pair<ZukuThread, String?>>?>(null) }
    var picked by remember { mutableStateOf<Set<String>?>(null) }
    var menu by remember { mutableStateOf<ZukuThread?>(null) }
    var deleting by remember { mutableStateOf(false) }
    LaunchedEffect(words, known) {
        if (words.isBlank()) found = null
        else {
            delay(160)
            found = ZukuThreads.search(words.trim())
        }
    }
    BackHandler(enabled = active && picked != null) { picked = null }

    val row: @Composable (ZukuThread, String?) -> Unit = { thread, note ->
        val live = state.talks[thread.id]?.takeIf { it.id == state.live }
        ThreadRow(
            thread, note = when {
                live != null && asked != null -> stringResource(R.string.zuku_chat_needs_you)
                live != null -> live.work?.word?.let { "$it…" }
                else -> note
            },
            here = thread.id == state.shown && picked == null, working = live != null, asking = live != null && asked != null,
            picked = picked?.contains(thread.id),
            onClick = {
                val some = picked
                if (some != null) picked = if (thread.id in some) some - thread.id else some + thread.id
                else { ZukuChat.open(thread); onClose() }
            },
            onLong = { if (picked == null) menu = thread }
        )
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            val some = picked
            if (some != null) {
                ChatIconButton(ChatIcons.x, stringResource(android.R.string.cancel)) { picked = null }
                Text(pluralStringResource(R.plurals.zuku_chat_selected, some.size, some.size), Modifier.weight(1f).padding(start = 6.dp), style = ChatType.head)
                ChatIconButton(ChatIcons.trash, stringResource(R.string.zuku_delete), tint = colors.danger, enabled = some.isNotEmpty()) { deleting = true }
            } else {
                Text(stringResource(R.string.zuku_chat_title), Modifier.weight(1f), style = ChatType.title)
                ChatIconButton(ChatIcons.compose, stringResource(R.string.zuku_chat_new)) { onNew() }
            }
        }
        ChatField(
            typed, stringResource(R.string.zuku_chat_search), Modifier.padding(horizontal = 12.dp, vertical = 6.dp), ChatIcons.search,
            ChatType.label.copy(fontWeight = FontWeight.Normal)
        ) { typed = it }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)) {
            val hits = found
            val all = known.orEmpty()
            if (hits != null) {
                if (hits.isEmpty()) item { Quiet(stringResource(R.string.zuku_chat_nothing, words.trim())) }
                items(hits, key = { it.first.id }) { (thread, note) -> row(thread, note) }
            } else {
                item { PlaceRow(ChatIcons.module, stringResource(R.string.zuku_title), onLeave) }
                if (known != null && all.isEmpty()) item { Quiet(stringResource(R.string.zuku_chat_none)) }
                part(R.string.zuku_chat_pinned, all.filter { it.pinned }, row)
                val age = ages(System.currentTimeMillis())
                val rest = all.filter { !it.pinned }.groupBy { age(it.updated) }
                Age.entries.forEach { part(it.title, rest[it].orEmpty(), row) }
            }
        }
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) {
            Line()
            PlaceRow(ChatIcons.sliders, stringResource(R.string.zuku_chat_setup), onSetup)
        }
    }

    menu?.let { thread ->
        ThreadMenu(thread, onClose = { menu = null }, onSelect = { picked = setOf(thread.id); menu = null })
    }
    val some = picked
    if (deleting && some != null) ChatConfirm(
        pluralStringResource(R.plurals.zuku_chat_delete_many, some.size, some.size), stringResource(R.string.zuku_chat_delete_body),
        stringResource(R.string.zuku_delete), onClose = { deleting = false }
    ) {
        ZukuChat.delete(known.orEmpty().filter { it.id in some })
        picked = null
    }
}

private fun LazyListScope.part(title: Int, threads: List<ZukuThread>, row: @Composable (ZukuThread, String?) -> Unit) {
    if (threads.isEmpty()) return
    item(key = "title $title") {
        Text(stringResource(title), Modifier.padding(start = 12.dp, top = 18.dp, bottom = 5.dp), style = ChatType.small, color = Chat.colors.subtle)
    }
    items(threads, key = { it.id }) { Box(Modifier.animateItem()) { row(it, null) } }
}

@Composable
private fun Quiet(text: String) = Text(text, Modifier.padding(12.dp), style = ChatType.small, color = Chat.colors.subtle)

@Composable
private fun PlaceRow(icon: ImageVector, text: String, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 13.dp),
    horizontalArrangement = Arrangement.spacedBy(13.dp), verticalAlignment = Alignment.CenterVertically
) {
    ChatIcon(icon, tint = Chat.colors.muted, size = 20.dp)
    Text(text, Modifier.weight(1f), style = ChatType.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun ThreadRow(
    thread: ZukuThread, note: String?, here: Boolean, working: Boolean, asking: Boolean, picked: Boolean?, onClick: () -> Unit, onLong: () -> Unit
) {
    val colors = Chat.colors
    val haptics = LocalHapticFeedback.current
    val back = if (picked == true) colors.accent.copy(alpha = 0.14f) else if (here) colors.raised else Color.Transparent
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(back)
            .combinedClickable(
                onClick = onClick, onLongClickLabel = stringResource(R.string.zuku_chat_more),
                onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onLong() }
            )
            .padding(horizontal = 12.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(11.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        if (picked != null) Box(
            Modifier.size(20.dp).clip(CircleShape).background(if (picked) colors.accent else Color.Transparent)
                .border(1.5.dp, if (picked) colors.accent else colors.strong, CircleShape),
            contentAlignment = Alignment.Center
        ) { if (picked) ChatIcon(ChatIcons.check, tint = colors.page, size = 13.dp) }
        Column(Modifier.weight(1f)) {
            Text(
                thread.title, style = ChatType.label.copy(fontWeight = if (thread.unread) FontWeight.SemiBold else FontWeight.Normal),
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (!note.isNullOrBlank()) Text(
                note, style = ChatType.tiny.copy(fontWeight = FontWeight.Normal), color = if (asking) colors.warn else colors.subtle,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        when {
            asking -> Dot(colors.warn)
            working -> Sign(thread.ai, 14.dp, moving = true)
            thread.unread -> Dot(colors.accent)
            else -> Dot(if (thread.ai == ZukuAi.CLAUDE) colors.clay.copy(alpha = 0.75f) else colors.strong, 5.dp)
        }
    }
}
