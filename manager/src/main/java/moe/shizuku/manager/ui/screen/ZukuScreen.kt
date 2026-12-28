package moe.shizuku.manager.ui.screen

import android.app.StatusBarManager
import android.content.Context
import android.os.Build
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ui.chat.ZukuChatPage
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.ExpressiveCard
import moe.shizuku.manager.ui.component.ExpressiveSwitch
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.ui.component.StopConfirmation
import moe.shizuku.manager.zuku.Zuku
import moe.shizuku.manager.zuku.ZukuAccess
import moe.shizuku.manager.zuku.ZukuHand
import moe.shizuku.manager.zuku.ZukuAiSetup
import moe.shizuku.manager.zuku.ZukuApps
import moe.shizuku.manager.zuku.ZukuCatalog
import moe.shizuku.manager.zuku.ZukuChat
import moe.shizuku.manager.zuku.ZukuIcon
import moe.shizuku.manager.zuku.ZukuKind
import moe.shizuku.manager.zuku.ZukuModule
import moe.shizuku.manager.zuku.ZukuNavigation
import moe.shizuku.manager.zuku.ZukuRunActivity
import moe.shizuku.manager.zuku.ZukuRunner
import moe.shizuku.manager.zuku.ZukuStep
import moe.shizuku.manager.zuku.ZukuThread
import moe.shizuku.manager.zuku.ZukuThreads
import moe.shizuku.manager.zuku.ZukuTiles
import moe.shizuku.manager.zuku.ZukuTree
import moe.shizuku.manager.zuku.ZukuWidgetProvider

/** Where in Zuku Modules somebody is. */
internal sealed interface ZukuPage {
    data object List : ZukuPage
    data class Module(val id: String) : ZukuPage
    data class Edit(val module: ZukuModule) : ZukuPage
    data object Setup : ZukuPage
    data object Chat : ZukuPage
}

/** Turning the phone keeps somebody where they are. Only what is being edited is not kept. */
private val PagesSaver = listSaver<List<ZukuPage>, String>(
    save = { pages ->
        pages.mapNotNull { page ->
            when (page) {
                ZukuPage.List -> "list"
                ZukuPage.Setup -> "setup"
                ZukuPage.Chat -> "chat"
                is ZukuPage.Module -> "module:${page.id}"
                is ZukuPage.Edit -> null
            }
        }
    },
    restore = { saved ->
        saved.map { page ->
            when (page) {
                "setup" -> ZukuPage.Setup
                "chat" -> ZukuPage.Chat
                "list" -> ZukuPage.List
                else -> ZukuPage.Module(page.removePrefix("module:"))
            }
        }
    }
)

/** Zuku Modules, over the whole Modules tab. */
@Composable
fun ZukuModulesScreen(active: Boolean, bottomPadding: Dp, onBack: () -> Unit) {
    var pages by rememberSaveable(stateSaver = PagesSaver) { mutableStateOf(listOf(ZukuPage.List)) }
    val open: (ZukuPage) -> Unit = { pages = pages + it }
    val back: () -> Unit = { if (pages.size > 1) pages = pages.dropLast(1) else onBack() }
    BackHandler(enabled = active, onBack = back)

    val target by ZukuNavigation.target.collectAsState()
    LaunchedEffect(target) {
        target?.let {
            pages = listOf(ZukuPage.List, ZukuPage.Module(it))
            ZukuNavigation.target.value = null
        }
    }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { runCatching { ZukuApps.all() } } }

    val scope = rememberCoroutineScope()

    /** To the AI: straight to the chat, and to the setup for whoever never had one. */
    val ask: (String?) -> Unit = { module ->
        val state = ZukuChat.state.value
        val live = state.live?.let { state.talks[it] }
        // The one that was used last was ready then. If it is not any more, the chat says so.
        val ai = ZukuAiSetup.last
        when {
            ai == null -> { zukuAskAbout = module; open(ZukuPage.Setup) }
            module != null -> scope.launch { ZukuChat.openAbout(module, ai); open(ZukuPage.Chat) }
            // Whoever comes back while it works wants to see how it is getting on.
            live != null -> { ZukuChat.open(live.thread); open(ZukuPage.Chat) }
            else -> { ZukuChat.begin(ai); open(ZukuPage.Chat) }
        }
    }

    val page = pages.last()
    key(page) {
        when (page) {
            ZukuPage.List -> ZukuListPage(bottomPadding, back, open, ask) { thread -> ZukuChat.open(thread); open(ZukuPage.Chat) }
            is ZukuPage.Module -> ZukuModulePage(page.id, bottomPadding, back, open, ask)
            is ZukuPage.Edit -> ZukuEditPage(page.module, bottomPadding, back) { saved ->
                pages = listOf(ZukuPage.List, ZukuPage.Module(saved))
            }
            ZukuPage.Setup -> ZukuSetupPage(bottomPadding, back) { ai ->
                ZukuAiSetup.last = ai
                val now = ZukuChat.state.value.talk
                if (ZukuPage.Chat !in pages || now == null || !now.isEmpty) ZukuChat.begin(ai, zukuAskAbout) else ZukuChat.use(ai)
                zukuAskAbout = null
                pages = pages.filter { it != ZukuPage.Setup && it != ZukuPage.Chat } + ZukuPage.Chat
            }
            ZukuPage.Chat -> ZukuChatPage(active, onLeave = { pages = listOf(ZukuPage.List) }, onSetup = { open(ZukuPage.Setup) }, onModule = { open(ZukuPage.Module(it)) })
        }
    }
}

/** Which module somebody wanted to change with AI when there was no AI yet. */
internal var zukuAskAbout: String? = null

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ZukuFrame(
    title: String,
    bottomPadding: Dp,
    onBack: () -> Unit,
    actions: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            windowInsets = watchTopAppBarInsets(),
            navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.zuku_back)) }
            },
            actions = { actions() }
        )
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = bottomPadding + 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content
        )
    }
}

@Composable
internal fun ZukuHeading(text: String) =
    Text(text, Modifier.padding(start = 4.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)

@Composable
internal fun ZukuNote(text: String) =
    Text(text, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** How many of the last conversations are on the page. The others are in the chat's own list. */
private const val RECENT = 3

@Composable
private fun ZukuListPage(
    bottomPadding: Dp, onBack: () -> Unit, open: (ZukuPage) -> Unit, ask: (String?) -> Unit, onThread: (ZukuThread) -> Unit
) {
    val changes by Zuku.changes.collectAsState()
    val threads by ZukuThreads.list.collectAsState()
    var entries by remember { mutableStateOf<List<Zuku.Entry>?>(null) }
    LaunchedEffect(changes) { entries = withContext(Dispatchers.IO) { Zuku.list() } }

    ZukuFrame(stringResource(R.string.zuku_title), bottomPadding, onBack, actions = {
        IconButton(onClick = { open(ZukuPage.Setup) }) {
            Icon(Icons.Outlined.Settings, contentDescription = stringResource(R.string.zuku_ai_settings))
        }
    }) {
        ExpressiveCard(
            icon = Icons.Outlined.AutoAwesome,
            title = stringResource(R.string.zuku_make_with_ai),
            body = stringResource(R.string.zuku_make_with_ai_body),
            onClick = { ask(null) }
        )
        ExpressiveCard(
            icon = Icons.Outlined.Edit,
            title = stringResource(R.string.zuku_make_by_hand),
            body = stringResource(R.string.zuku_make_by_hand_body),
            onClick = { open(ZukuPage.Edit(ZukuModule(id = "", name = ""))) }
        )
        val recent = threads.orEmpty().take(RECENT)
        if (recent.isNotEmpty()) {
            ZukuHeading(stringResource(R.string.zuku_chat_recent))
            key(recent) { SegmentedColumn {
                recent.forEach { thread ->
                    item {
                        SegmentedListItem(
                            headlineContent = { Text(thread.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = { Text("${thread.ai.label}, ${DateUtils.getRelativeTimeSpanString(thread.updated)}") },
                            onClick = { onThread(thread) }
                        )
                    }
                }
            } }
        }
        val list = entries ?: return@ZukuFrame
        ZukuHeading(stringResource(R.string.zuku_yours))
        if (list.isEmpty()) ZukuNote(stringResource(R.string.zuku_none))
        // Keyed, as every list here that can change is: the lines between rows are counted when the
        // card is made, and a card that is only updated would draw one above its first row.
        else key(list) { SegmentedColumn {
            list.forEach { entry ->
                item {
                    SegmentedListItem(
                        headlineContent = { Text(entry.module.name) },
                        supportingContent = { Text(zukuStatus(entry)) },
                        leadingContent = { ZukuPicture(entry.module) },
                        trailingContent = { if (entry.approved) ZukuRunControl(entry) },
                        focusableOnTelevision = false,
                        centerSlots = true,
                        onClick = { open(ZukuPage.Module(entry.module.id)) }
                    )
                }
            }
        } }
    }
}

/** The module's own icon, or the one of a module without. */
@Composable
internal fun ZukuPicture(module: ZukuModule, size: Dp = 24.dp) {
    val drawn = remember(module.icon) { ZukuIcon.bitmap(module.icon)?.asImageBitmap() }
    if (drawn == null) Icon(Icons.Outlined.Widgets, contentDescription = null, Modifier.size(size))
    else Icon(drawn, contentDescription = null, Modifier.size(size))
}

@Composable
private fun zukuStatus(entry: Zuku.Entry): String = when {
    entry.isNew -> stringResource(R.string.zuku_status_new)
    entry.draft != null -> stringResource(R.string.zuku_status_changed)
    !entry.approved -> stringResource(R.string.zuku_state_review)
    entry.module.description.isNotBlank() -> entry.module.description
    else -> entry.module.steps.take(2).joinToString(", ") { ZukuCatalog.says(it, ZukuApps::knownLabel) }
}

/** The switch of a switch and the button of an action. The question about Shizuku comes first. */
@Composable
internal fun ZukuRunControl(entry: Zuku.Entry) {
    val context = LocalContext.current
    val go = { on: Boolean ->
        val steps = if (on) entry.module.steps else entry.module.undo
        val stops = ZukuRunner.stopsShizuku(steps, context.packageName, Zuku.user)
        StopConfirmation.ask(if (stops) R.string.confirm_stop_message else null) {
            ZukuRunActivity.runAndSay(context.applicationContext, entry, on, confirmed = stops)
        }
    }
    if (entry.module.kind == ZukuKind.SWITCH) ExpressiveSwitch(checked = entry.on, onCheckedChange = go)
    else PillButton(onClick = { go(true) }) { Text(stringResource(R.string.zuku_run)) }
}

/** The steps as a numbered list of sentences. A script opens to its code on a tap. */
@Composable
internal fun ZukuSteps(steps: List<ZukuStep>) {
    SegmentedColumn {
        val rows = ZukuTree.rows(steps).filter { it.step != null }
        rows.forEach { row ->
            item {
                val step = row.step!!
                val code = step.values["code"]
                var shown by remember(step) { mutableStateOf(false) }
                Column(
                    Modifier.fillMaxWidth()
                        .then(if (code != null) Modifier.clickable { shown = !shown } else Modifier)
                        .padding(start = 16.dp + 20.dp * row.depth, end = 16.dp, top = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val branch = row.path.getOrNull(row.path.size - 2).takeIf { row.path.size > 1 }
                    if (branch == 1 && row.path.last() == 0) {
                        Text(stringResource(R.string.zuku_else), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    Text(
                        "${row.path.last() + 1}. ${ZukuCatalog.says(step, ZukuApps::knownLabel)}",
                        style = MaterialTheme.typography.bodyLarge,
                        textDecoration = if (step.skip) TextDecoration.LineThrough else null
                    )
                    if (step.skip) Text(stringResource(R.string.zuku_skipped), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (code != null) {
                        Text(
                            stringResource(if (shown) R.string.zuku_hide_code else R.string.zuku_show_code),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary
                        )
                        if (shown) SelectionContainer {
                            Text(code, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ZukuWhole(module: ZukuModule) {
    if (module.triggers.isNotEmpty()) {
        ZukuHeading(stringResource(R.string.zuku_when))
        SegmentedColumn {
            module.triggers.forEach { trigger ->
                item {
                    var shown by remember(trigger) { mutableStateOf(false) }
                    val code = trigger.values["code"]
                    SegmentedListItem(
                        headlineContent = { Text(ZukuCatalog.says(trigger, ZukuApps::knownLabel)) },
                        supportingContent = if (code == null) null else {
                            { Text(if (shown) code else stringResource(R.string.zuku_show_code), fontFamily = if (shown) FontFamily.Monospace else null) }
                        },
                        onClick = if (code == null) null else { { shown = !shown } }
                    )
                }
            }
        }
    }
    val switch = module.kind == ZukuKind.SWITCH
    ZukuHeading(stringResource(if (switch) R.string.zuku_steps_on else R.string.zuku_steps))
    ZukuSteps(module.steps)
    if (switch) {
        ZukuHeading(stringResource(R.string.zuku_steps_off))
        ZukuSteps(module.undo)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ZukuModulePage(id: String, bottomPadding: Dp, onBack: () -> Unit, open: (ZukuPage) -> Unit, ask: (String?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val changes by Zuku.changes.collectAsState()
    var entry by remember { mutableStateOf<Zuku.Entry?>(null) }
    var log by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf(false) }
    var tile by remember { mutableStateOf(false) }
    var placing by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    var blocked by remember { mutableStateOf(false) }
    LaunchedEffect(changes) {
        val read = withContext(Dispatchers.IO) { Zuku.get(id) to Zuku.log(id) }
        tile = withContext(Dispatchers.IO) { ZukuTiles.of(id) != null }
        if (read.first == null) onBack()
        entry = read.first
        log = read.second
    }
    val now = entry ?: return ZukuFrame("", bottomPadding, onBack) {}
    val module = now.module

    ZukuFrame(module.name, bottomPadding, onBack) {
        val draft = now.draft
        if (draft != null || !now.approved) {
            // What is approved is read first: the whole of it, and before anything can be pressed.
            val shown = draft ?: module
            ZukuNote(stringResource(if (now.isNew) R.string.zuku_review_new else R.string.zuku_review_changed))
            if (shown.icon.isNotBlank()) ZukuPicture(shown, 48.dp)
            if (shown.description.isNotBlank()) Text(shown.description, style = MaterialTheme.typography.bodyLarge)
            ZukuWhole(shown)
            if (ZukuRunner.stopsShizuku(shown.steps + shown.undo, context.packageName, Zuku.user)) {
                Text(stringResource(R.string.zuku_review_stops), color = MaterialTheme.colorScheme.error)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val hand = remember { ZukuHand() }
                PillButton(modifier = hand.modifier, onClick = {
                    // While an AI is at work a press may be its own. At any other time there is nobody
                    // else it could be, and a phone may well be used from a computer.
                    if (ZukuAccess.busy || ZukuChat.state.value.working) hand.only(context) { Zuku.accept(shown) } else Zuku.accept(shown)
                }) { Text(stringResource(R.string.zuku_approve)) }
                PillButtonQuiet(onClick = { open(ZukuPage.Edit(shown)) }) { Text(stringResource(R.string.zuku_edit)) }
                PillButtonQuiet(onClick = { ask(id) }) { Text(stringResource(R.string.zuku_edit_ai)) }
                if (draft != null) PillButtonQuiet(onClick = { Zuku.discardDraft(id) }) { Text(stringResource(R.string.zuku_discard)) }
            }
            if (now.isNew) return@ZukuFrame
        }

        if (now.approved) {
            if (module.description.isNotBlank()) Text(module.description, style = MaterialTheme.typography.bodyLarge)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (module.icon.isNotBlank()) ZukuPicture(module, 32.dp)
                Text(
                    when {
                        now.shown.isNotEmpty() -> now.shown
                        module.kind == ZukuKind.SWITCH -> stringResource(if (now.on) R.string.state_on else R.string.state_off)
                        now.lastRun == 0L -> stringResource(R.string.zuku_never_ran)
                        else -> stringResource(
                            if (now.lastOk) R.string.zuku_ran_ok else R.string.zuku_ran_failed,
                            DateUtils.getRelativeTimeSpanString(now.lastRun).toString()
                        )
                    },
                    Modifier.weight(1f), style = MaterialTheme.typography.titleMedium
                )
                ZukuRunControl(now)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(onClick = { ask(id) }) {
                    Icon(Icons.Outlined.AutoAwesome, contentDescription = null, Modifier.padding(end = 6.dp).size(18.dp))
                    Text(stringResource(R.string.zuku_edit_ai))
                }
                PillButtonQuiet(onClick = { open(ZukuPage.Edit(module)) }) { Text(stringResource(R.string.zuku_edit)) }
                PillButtonQuiet(onClick = {
                    scope.launch { if (ZukuWidgetProvider.blocked(context)) blocked = true else addWidget(context, id) }
                }) { Text(stringResource(R.string.zuku_add_widget)) }
                PillButtonQuiet(enabled = !placing, onClick = {
                    placing = true
                    scope.launch {
                        if (tile) ZukuTiles.remove(context, id) else addTile(context, module)
                        placing = false
                    }
                }) { Text(stringResource(if (tile) R.string.zuku_remove_tile else R.string.zuku_add_tile)) }
            }
            ZukuWhole(module)
            if (module.triggers.isNotEmpty()) SegmentedColumn {
                item {
                    SegmentedListItem(
                        headlineContent = { Text(stringResource(R.string.zuku_armed)) },
                        supportingContent = { Text(stringResource(R.string.zuku_armed_body)) },
                        switchState = now.armed,
                        onSwitchChange = { Zuku.setArmed(id, it) }
                    )
                }
            }
        }

        key(log.isNotBlank(), now.canUndoEdit && draft == null) { SegmentedColumn {
            if (log.isNotBlank()) item {
                SegmentedListItem(
                    headlineContent = { Text(stringResource(R.string.zuku_last_run)) },
                    supportingContent = if (!showLog) null else {
                        { SelectionContainer { Text(log, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) } }
                    },
                    onClick = { showLog = !showLog }
                )
            }
            if (now.canUndoEdit && draft == null) item {
                SegmentedListItem(
                    headlineContent = { Text(stringResource(R.string.zuku_undo_edit)) },
                    supportingContent = { Text(stringResource(R.string.zuku_undo_edit_body)) },
                    onClick = { Zuku.undoEdit(id) }
                )
            }
            item {
                SegmentedListItem(
                    headlineContent = { Text(stringResource(R.string.zuku_delete), color = MaterialTheme.colorScheme.error) },
                    onClick = { deleting = true }
                )
            }
        } }
    }

    if (deleting) AppAlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text(stringResource(R.string.zuku_delete_title, module.name)) },
        text = { Text(stringResource(if (now.on) R.string.zuku_delete_body_on else R.string.zuku_delete_body)) },
        confirmButton = {
            PillButton(onClick = { deleting = false; Zuku.scope.launch { Zuku.delete(id) } }) { Text(stringResource(R.string.zuku_delete)) }
        },
        dismissButton = { PillButtonQuiet(onClick = { deleting = false }) { Text(stringResource(android.R.string.cancel)) } }
    )

    if (blocked) AppAlertDialog(
        onDismissRequest = { blocked = false },
        title = { Text(stringResource(R.string.zuku_widget_blocked_title)) },
        text = { Text(stringResource(R.string.zuku_widget_blocked_body)) },
        confirmButton = {
            PillButton(onClick = {
                blocked = false
                scope.launch { ZukuWidgetProvider.unblock(context); addWidget(context, id) }
            }) { Text(stringResource(R.string.zuku_ask_allow)) }
        },
        dismissButton = { PillButtonQuiet(onClick = { blocked = false }) { Text(stringResource(android.R.string.cancel)) } }
    )
}

private fun addWidget(context: Context, id: String) {
    if (!ZukuWidgetProvider.pin(context, id)) Toast.makeText(context, R.string.zuku_widget_by_hand, Toast.LENGTH_LONG).show()
}

/** Gives the module its tile and puts it in the shade. Where that is not to be had, Android asks or the person does it. */
private suspend fun addTile(context: Context, module: ZukuModule) {
    fun say(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    when (ZukuTiles.place(context, module.id)) {
        ZukuTiles.Placed.YES -> say(context.getString(R.string.zuku_tile_added, module.name))
        ZukuTiles.Placed.NONE_LEFT -> say(context.getString(R.string.zuku_tile_none_left, ZukuTiles.SLOTS.size))
        ZukuTiles.Placed.NOT_SHOWN -> {
            val slot = ZukuTiles.of(module.id)
            if (slot != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.getSystemService(StatusBarManager::class.java)?.requestAddTileService(
                    ZukuTiles.component(context, slot), module.name, ZukuTiles.icon(context, module), context.mainExecutor
                ) {}
            } else say(context.getString(R.string.zuku_tile_by_hand))
        }
    }
}
