package moe.shizuku.manager.ui.chat

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ui.screen.watchTopAppBarInsets
import moe.shizuku.manager.zuku.Zuku
import moe.shizuku.manager.zuku.ZukuAccess
import moe.shizuku.manager.zuku.ZukuAi
import moe.shizuku.manager.zuku.ZukuAiSetup
import moe.shizuku.manager.zuku.ZukuChat
import moe.shizuku.manager.zuku.ZukuItem
import moe.shizuku.manager.zuku.ZukuTalk
import moe.shizuku.manager.zuku.ZukuThread
import moe.shizuku.manager.zuku.ZukuThreads
import rikka.core.util.ClipboardUtils

internal fun Context.copy(text: String) {
    if (ClipboardUtils.put(this, text)) Toast.makeText(this, R.string.zuku_copied, Toast.LENGTH_SHORT).show()
}

internal fun Context.share(text: String) {
    runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)) }
}

/** The chats with the AI. [active] is whether the tab they are on is the one on the screen. */
@Composable
internal fun ZukuChatPage(active: Boolean, onLeave: () -> Unit, onSetup: () -> Unit, onModule: (String) -> Unit) = ChatTheme {
    val state by ZukuChat.state.collectAsState()
    // Android may end the app behind somebody's back. The conversation they were in is on the disk.
    var last by rememberSaveable { mutableStateOf<String?>(null) }
    val talk = state.talk
    if (talk == null) {
        LaunchedEffect(Unit) { ZukuThreads.find(last)?.let(ZukuChat::open) ?: onLeave() }
        return@ChatTheme
    }
    SideEffect { last = talk.id }
    val asked by ZukuAccess.pending.collectAsState()
    var drawer by rememberSaveable { mutableStateOf(false) }

    // While somebody is looking, the AI asks its questions here. When they leave with one open, it goes after them.
    val resumed by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val looking = active && resumed.isAtLeast(Lifecycle.State.RESUMED)
    DisposableEffect(looking) {
        ZukuChat.onScreen = looking
        if (looking) ZukuChat.seen()
        onDispose {
            ZukuChat.onScreen = false
            if (looking) ZukuAccess.remind()
        }
    }
    LaunchedEffect(talk.thread.ai) { ZukuAiSetup.check(talk.thread.ai) }

    Drawer(
        drawer, active, { drawer = it },
        sidebar = {
            Sidebar(
                active, onClose = { drawer = false }, onLeave = onLeave, onSetup = onSetup,
                onNew = { ZukuChat.begin(talk.thread.ai); drawer = false }
            )
        }
    ) {
        Conversation(
            talk, waiting = asked.takeIf { ZukuChat.asksHere || state.live == null || state.live == talk.id },
            elsewhere = state.live?.takeIf { it != talk.id }?.let { state.talks[it] }?.thread, needsYou = asked != null,
            onChats = { drawer = true }, onSetup = onSetup, onModule = onModule
        )
    }
}

@Composable
private fun Conversation(
    talk: ZukuTalk, waiting: ZukuAccess.Question?, elsewhere: ZukuThread?, needsYou: Boolean,
    onChats: () -> Unit, onSetup: () -> Unit, onModule: (String) -> Unit
) {
    val colors = Chat.colors
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val list = rememberLazyListState()
    var below by remember { mutableStateOf(150.dp) }
    var menu by remember { mutableStateOf<String?>(null) }
    var more by remember { mutableStateOf(false) }
    var model by remember { mutableStateOf(false) }
    var access by remember { mutableStateOf(false) }
    var full by remember { mutableStateOf(ZukuAccess.full) }

    val rows = remember(talk.items, talk.working) { chatEntries(talk.items, talk.working).asReversed() }
    val atEnd by remember { derivedStateOf { list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset < 60 } }
    var follow by remember(talk.id) { mutableStateOf(true) }
    LaunchedEffect(list.isScrollInProgress) { if (!list.isScrollInProgress) follow = atEnd }
    LaunchedEffect(talk.id, rows.size, talk.working) {
        if (follow || (rows.firstOrNull() as? ChatEntry.One)?.item is ZukuItem.User) list.scrollToItem(0)
    }
    val answer: (ZukuItem.End) -> String = { end ->
        talk.items.takeWhile { it.id != end.id }.takeLastWhile { it !is ZukuItem.User }.filterIsInstance<ZukuItem.Ai>().joinToString("\n\n") { it.text }
    }

    Box(Modifier.fillMaxSize().imePadding()) {
        if (talk.isEmpty && talk.loaded) Empty(talk, onSetup, Modifier.fillMaxSize().padding(top = 60.dp, bottom = below))
        // From the end up, so that what comes in pushes the rest away and what is read does not move.
        else LazyColumn(
            Modifier.fillMaxSize(), list, reverseLayout = true,
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 68.dp, bottom = below + 8.dp),
            verticalArrangement = Arrangement.spacedBy(15.dp, Alignment.Top)
        ) {
            talk.work?.takeIf { waiting == null }?.let { work ->
                item(key = "working") { Working(talk.thread.ai, work, Modifier.padding(top = 4.dp, bottom = 6.dp)) }
            }
            items(rows, key = { it.key }) { entry ->
                Box(Modifier.animateItem(fadeInSpec = tween(180), placementSpec = null, fadeOutSpec = null)) {
                    EntryRow(entry, talk.thread.ai, answer, { menu = it }, onModule)
                }
            }
        }

        // The top fades into the conversation.
        Row(
            Modifier.fillMaxWidth()
                .background(Brush.verticalGradient(0f to colors.page, 0.72f to colors.page.copy(alpha = 0.92f), 1f to colors.page.copy(alpha = 0f)))
                .windowInsetsPadding(watchTopAppBarInsets()).height(62.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box {
                ChatIconButton(ChatIcons.menu, stringResource(R.string.zuku_chat_title), onClick = onChats)
                if (elsewhere != null) Dot(if (needsYou) colors.warn else colors.accent, modifier = Modifier.align(Alignment.TopEnd).offset((-9).dp, 10.dp))
            }
            Box(Modifier.weight(1f)) { ModelButton(talk.thread.ai) { model = true } }
            if (!talk.isEmpty) {
                ChatIconButton(ChatIcons.compose, stringResource(R.string.zuku_chat_new)) { ZukuChat.begin(talk.thread.ai, talk.thread.module) }
                ChatIconButton(ChatIcons.more, stringResource(R.string.zuku_chat_more)) { more = true }
            }
        }

        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Brush.verticalGradient(0f to colors.page.copy(alpha = 0f), 0.22f to colors.page.copy(alpha = 0.94f), 1f to colors.page))
                .navigationBarsPadding().onSizeChanged { below = with(density) { it.height.toDp() } }
                .padding(start = 10.dp, end = 10.dp, top = 14.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AnimatedVisibility(
                !atEnd && rows.size > 2, Modifier.align(Alignment.CenterHorizontally), enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut()
            ) {
                ChatIconButton(ChatIcons.toEnd, stringResource(R.string.zuku_chat_newest), size = 19.dp, box = 40.dp, fill = colors.high) {
                    follow = true
                    scope.launch { list.animateScrollToItem(0) }
                }
            }
            if (elsewhere != null) Text(
                stringResource(R.string.zuku_chat_elsewhere),
                Modifier.fillMaxWidth().clip(Pill).clickable { ZukuChat.open(elsewhere) }.padding(vertical = 8.dp),
                style = ChatType.small, color = colors.muted, textAlign = TextAlign.Center
            )
            AnimatedContent(
                waiting, transitionSpec = { (slideInVertically(spring(stiffness = 500f)) { it / 3 } + fadeIn()) togetherWith fadeOut() }, label = "below"
            ) { question ->
                if (question != null) AskPanel(question) else Composer(talk, elsewhere != null, full) { access = true }
            }
        }
    }

    menu?.let { TextMenu(it) { menu = null } }
    if (more) ThreadMenu(talk.thread, onClose = { more = false }, items = talk.items)
    if (model) ModelSheet(talk.thread.ai, { model = false }, if (talk.isEmpty) ZukuChat::use else null)
    if (access) AccessSheet(full, { access = false }) { ZukuAccess.full = it; full = it }
}

/** The AI and how it is set, and the way to set it differently. */
@Composable
private fun ModelButton(ai: ZukuAi, onClick: () -> Unit) {
    val colors = Chat.colors
    val states by ZukuAiSetup.state.collectAsState()
    val state = states.getValue(ai)
    Row(
        Modifier.clip(Pill).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            if (state.choice.model.isEmpty()) ai.label else modelName(state), Modifier.weight(1f, fill = false),
            style = ChatType.head, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        if (state.choice.effort.isNotEmpty()) Text(
            effortName(state.choice.effort), style = ChatType.head.copy(fontWeight = FontWeight.Normal), color = colors.subtle, maxLines = 1
        )
        ChatIcon(ChatIcons.down, tint = colors.subtle, size = 15.dp)
    }
}

/** Before anything was said: what this is for, and a few ideas to begin with. */
@Composable
private fun Empty(talk: ZukuTalk, onSetup: () -> Unit, modifier: Modifier) {
    val colors = Chat.colors
    val ai = talk.thread.ai
    val states by ZukuAiSetup.state.collectAsState()
    val state = states.getValue(ai)
    val id = talk.thread.module
    var name by remember(id) { mutableStateOf<String?>(null) }
    LaunchedEffect(id) { name = id?.let { withContext(Dispatchers.IO) { Zuku.get(it) }?.let { entry -> (entry.draft ?: entry.module).name } } }
    // With the keyboard up there may be little room: the ideas go first, and then the sign.
    BoxWithConstraints(modifier) {
        val room = maxHeight
        Column(Modifier.fillMaxSize().padding(horizontal = 26.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            if (room > 190.dp) {
                Sign(ai, 46.dp)
                Spacer(Modifier.height(18.dp))
            }
            Text(stringResource(if (id == null) R.string.zuku_chat_hello else R.string.zuku_chat_hello_edit), style = ChatType.hero, textAlign = TextAlign.Center)
            if (id == null) Text(
                stringResource(R.string.zuku_chat_hello_body, ai.label), Modifier.padding(top = 8.dp),
                style = ChatType.body, color = colors.subtle, textAlign = TextAlign.Center
            ) else Row(
                Modifier.padding(top = 12.dp).clip(Pill).background(colors.raised).clickable { ZukuChat.aboutNothing() }.padding(horizontal = 14.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                ChatIcon(ChatIcons.module, tint = colors.muted, size = 16.dp)
                Text(name ?: id, Modifier.weight(1f, fill = false), style = ChatType.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                ChatIcon(ChatIcons.x, tint = colors.subtle, size = 14.dp)
            }
            if (state.checked && !state.ready) {
                Spacer(Modifier.height(22.dp))
                Text(stringResource(R.string.zuku_chat_not_ready, ai.label), style = ChatType.small, color = colors.muted, textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                ChatButton(stringResource(R.string.zuku_chat_setup), onClick = onSetup)
            } else if (room > 380.dp) {
                Spacer(Modifier.height(26.dp))
                val ideas = if (id == null) listOf(R.string.zuku_chat_idea_1, R.string.zuku_chat_idea_2, R.string.zuku_chat_idea_3)
                else listOf(R.string.zuku_chat_change_1, R.string.zuku_chat_change_2, R.string.zuku_chat_change_3)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    ideas.forEach { idea ->
                        val text = stringResource(idea)
                        Text(
                            text, Modifier.clip(Pill).border(1.dp, colors.line, Pill).clickable { ZukuChat.suggest(text) }.padding(horizontal = 17.dp, vertical = 11.dp),
                            style = ChatType.small, color = colors.muted, textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}

/** What can be done with something that was said. */
@Composable
private fun TextMenu(text: String, onClose: () -> Unit) {
    val context = LocalContext.current
    var select by remember { mutableStateOf(false) }
    ChatSheet(onClose) {
        if (select) SelectionContainer(Modifier.padding(horizontal = 22.dp, vertical = 10.dp)) { Text(text, style = ChatType.body) }
        else {
            ChatRow(stringResource(R.string.zuku_chat_copy), icon = ChatIcons.copy) { context.copy(text); onClose() }
            ChatRow(stringResource(R.string.zuku_chat_select_text), icon = ChatIcons.select) { select = true }
            ChatRow(stringResource(R.string.zuku_chat_share), icon = ChatIcons.share) { context.share(text); onClose() }
        }
    }
}

private enum class Doing { CHOOSING, RENAMING, DELETING }

/** What can be done with a conversation. */
@Composable
internal fun ThreadMenu(thread: ZukuThread, onClose: () -> Unit, items: List<ZukuItem>? = null, onSelect: (() -> Unit)? = null) {
    val context = LocalContext.current
    var doing by remember { mutableStateOf(Doing.CHOOSING) }
    when (doing) {
        Doing.DELETING -> ChatConfirm(
            stringResource(R.string.zuku_chat_delete_title), stringResource(R.string.zuku_chat_delete_body), stringResource(R.string.zuku_delete), onClose
        ) { ZukuChat.delete(listOf(thread)) }
        Doing.RENAMING -> ChatSheet(onClose) {
            // All of it is chosen: whoever types replaces it, and whoever taps changes it.
            var name by remember { mutableStateOf(TextFieldValue(thread.title, TextRange(0, thread.title.length))) }
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(stringResource(R.string.zuku_chat_rename), style = ChatType.head)
                ChatField(name, stringResource(R.string.zuku_name), Modifier.focusRequester(focus)) { name = it }
                ChatButton(stringResource(R.string.zuku_save), Modifier.fillMaxWidth(), enabled = name.text.isNotBlank()) {
                    ZukuChat.change(thread.id) { it.copy(title = name.text.trim()) }
                    onClose()
                }
            }
        }
        Doing.CHOOSING -> ChatSheet(onClose) {
            Text(thread.title, Modifier.padding(horizontal = 22.dp, vertical = 8.dp), style = ChatType.head, maxLines = 2, overflow = TextOverflow.Ellipsis)
            ChatRow(stringResource(R.string.zuku_chat_rename), icon = ChatIcons.pen) { doing = Doing.RENAMING }
            ChatRow(stringResource(if (thread.pinned) R.string.zuku_chat_unpin else R.string.zuku_chat_pin), icon = ChatIcons.pin) {
                ZukuChat.change(thread.id) { it.copy(pinned = !it.pinned) }
                onClose()
            }
            onSelect?.let { ChatRow(stringResource(R.string.zuku_chat_select), icon = ChatIcons.check, onClick = it) }
            items?.let { ChatRow(stringResource(R.string.zuku_chat_share), icon = ChatIcons.share) { context.share(written(thread, it)); onClose() } }
            ChatRow(stringResource(R.string.zuku_delete), icon = ChatIcons.trash, tint = Chat.colors.danger) { doing = Doing.DELETING }
        }
    }
}

/** The conversation as text, for somewhere else. */
internal fun written(thread: ZukuThread, items: List<ZukuItem>): String = buildString {
    append("# ${thread.title}\n\n")
    items.forEach { item ->
        when (item) {
            is ZukuItem.User -> append("> ${item.text.replace("\n", "\n> ")}\n\n")
            is ZukuItem.Ai -> append("${item.text}\n\n")
            is ZukuItem.Did -> append("- ${item.action.title}\n\n")
            else -> Unit
        }
    }
}
