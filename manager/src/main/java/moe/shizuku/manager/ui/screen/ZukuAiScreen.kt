package moe.shizuku.manager.ui.screen

import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.SegmentedCard
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.zuku.Zuku
import moe.shizuku.manager.zuku.ZukuAccess
import moe.shizuku.manager.zuku.ZukuAi
import moe.shizuku.manager.zuku.ZukuAiSetup
import moe.shizuku.manager.zuku.ZukuChat
import moe.shizuku.manager.zuku.ZukuChoice
import moe.shizuku.manager.zuku.ZukuHand
import moe.shizuku.manager.zuku.ZukuLink
import moe.shizuku.manager.zuku.ZukuLinux
import moe.shizuku.manager.zuku.ZukuModel
import moe.shizuku.manager.zuku.ZukuRelease
import moe.shizuku.manager.zuku.ZukuSignIn
import rikka.core.util.ClipboardUtils

private fun copy(context: Context, text: String) {
    if (ClipboardUtils.put(context, text)) Toast.makeText(context, R.string.zuku_copied, Toast.LENGTH_SHORT).show()
}

private fun openPage(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** Everything about the AI: which one, its account, its model, and what it may do. */
@Composable
internal fun ZukuSetupPage(bottomPadding: Dp, onBack: () -> Unit, onChat: (ZukuAi) -> Unit) {
    val states by ZukuAiSetup.state.collectAsState()
    val context = LocalContext.current
    var full by remember { mutableStateOf(ZukuAccess.full) }
    LaunchedEffect(Unit) { ZukuAi.entries.forEach { ZukuAiSetup.check(it) } }

    ZukuFrame(stringResource(R.string.zuku_ai_settings), bottomPadding, onBack) {
        ZukuNote(stringResource(R.string.zuku_ai_intro))
        if (!ZukuAi.supported) ZukuNote(stringResource(R.string.zuku_ai_unsupported))
        else ZukuAi.entries.forEach { ai -> ProviderCard(ai, states.getValue(ai)) { onChat(ai) } }

        ZukuHeading(stringResource(R.string.zuku_ai_may))
        val hand = remember { ZukuHand() }
        SegmentedColumn(hand.modifier) {
            item {
                SegmentedListItem(
                    headlineContent = { Text(stringResource(R.string.zuku_full)) },
                    supportingContent = { Text(stringResource(if (full) R.string.zuku_full_on else R.string.zuku_full_off)) },
                    switchState = full,
                    onSwitchChange = { wanted ->
                        // Giving more is a person's to do. Taking it away is anybody's.
                        val change = { full = wanted; ZukuAccess.full = wanted }
                        if (wanted && ZukuAccess.busy) hand.only(context, change) else change()
                    }
                )
            }
        }
        ZukuNote(stringResource(R.string.zuku_full_note))
        LinuxCard()

        ZukuHeading(stringResource(R.string.zuku_link))
        LinkCard()
    }
}

/** The room the AI's Linux takes, and the way to have it back. Nothing until there is one. */
@Composable
private fun LinuxCard() {
    val context = LocalContext.current
    var size by remember { mutableStateOf<Long?>(null) }
    var removing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { size = ZukuLinux.size() }
    val taken = size ?: return
    SegmentedColumn {
        item {
            SegmentedListItem(
                headlineContent = { Text(stringResource(R.string.zuku_linux)) },
                supportingContent = { Text(stringResource(R.string.zuku_linux_body, Formatter.formatFileSize(context, taken))) },
                trailingContent = { PillButtonQuiet(onClick = { removing = true }) { Text(stringResource(R.string.zuku_remove)) } }
            )
        }
    }
    if (removing) AppAlertDialog(
        onDismissRequest = { removing = false },
        title = { Text(stringResource(R.string.zuku_linux_remove_title)) },
        text = { Text(stringResource(R.string.zuku_linux_remove_body)) },
        confirmButton = {
            PillButton(onClick = { removing = false; size = null; Zuku.scope.launch { ZukuLinux.remove() } }) { Text(stringResource(R.string.zuku_remove)) }
        },
        dismissButton = { PillButtonQuiet(onClick = { removing = false }) { Text(stringResource(android.R.string.cancel)) } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderCard(ai: ZukuAi, state: ZukuAiSetup.State, onChat: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var release by remember { mutableStateOf<ZukuRelease?>(null) }
    var looking by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf(false) }

    SegmentedCard {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(ai.label, style = MaterialTheme.typography.titleMedium)
            Text(
                when {
                    !state.checked -> stringResource(R.string.zuku_ai_checking)
                    state.version == null -> stringResource(R.string.zuku_ai_not_installed, ai.maker)
                    state.signedIn -> stringResource(R.string.zuku_ai_ready, state.version)
                    else -> stringResource(R.string.zuku_ai_signed_out, state.version)
                },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            state.progress?.let { progress ->
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                PillButtonQuiet(onClick = { ZukuAiSetup.cancelInstall(ai) }) { Text(stringResource(android.R.string.cancel)) }
            }
            (state.problem ?: problem)?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }

            SignInPart(ai, state.signIn)

            if (state.checked && state.progress == null && state.signIn == ZukuSignIn.None) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        state.version == null -> PillButton(enabled = !looking, onClick = {
                            looking = true
                            problem = null
                            scope.launch {
                                runCatching { ZukuAiSetup.release(ai) }
                                    .onSuccess { release = it }.onFailure { problem = it.message ?: it.toString() }
                                looking = false
                            }
                        }) { Text(stringResource(if (looking) R.string.zuku_ai_checking else R.string.zuku_ai_install)) }
                        !state.signedIn -> PillButton(onClick = { ZukuAiSetup.signIn(ai) }) { Text(stringResource(R.string.zuku_ai_sign_in)) }
                        else -> {
                            PillButton(onClick = onChat) { Text(stringResource(R.string.zuku_ai_chat)) }
                            PillButtonQuiet(onClick = { scope.launch { ZukuAiSetup.signOut(ai) } }) { Text(stringResource(R.string.zuku_ai_sign_out)) }
                        }
                    }
                    if (state.version != null) PillButtonQuiet(onClick = { removing = true }) { Text(stringResource(R.string.zuku_remove)) }
                }
            }
            if (state.ready) ModelRow(ai, state)
        }
    }

    release?.let { found ->
        AppAlertDialog(
            onDismissRequest = { release = null },
            title = { Text(stringResource(R.string.zuku_ai_install_title, ai.label)) },
            text = {
                Text(stringResource(R.string.zuku_ai_install_body, ai.label, found.version, Formatter.formatFileSize(context, found.size), ai.source, ai.maker))
            },
            confirmButton = { PillButton(onClick = { ZukuAiSetup.install(ai, found); release = null }) { Text(stringResource(R.string.zuku_ai_install)) } },
            dismissButton = { PillButtonQuiet(onClick = { release = null }) { Text(stringResource(android.R.string.cancel)) } }
        )
    }
    if (removing) AppAlertDialog(
        onDismissRequest = { removing = false },
        title = { Text(stringResource(R.string.zuku_ai_remove_title, ai.label)) },
        text = { Text(stringResource(R.string.zuku_ai_remove_body)) },
        confirmButton = { PillButton(onClick = { removing = false; scope.launch { ZukuAiSetup.remove(ai) } }) { Text(stringResource(R.string.zuku_remove)) } },
        dismissButton = { PillButtonQuiet(onClick = { removing = false }) { Text(stringResource(android.R.string.cancel)) } }
    )
}

@Composable
private fun SignInPart(ai: ZukuAi, signIn: ZukuSignIn) {
    val context = LocalContext.current
    var code by remember(ai) { mutableStateOf("") }
    when (signIn) {
        ZukuSignIn.None -> return
        ZukuSignIn.Starting -> {
            Text(stringResource(R.string.zuku_sign_in_starting))
            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
        }
        is ZukuSignIn.TypeThere -> {
            Text(stringResource(R.string.zuku_sign_in_type, ai.maker))
            SelectionContainer { Text(signIn.code, style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Monospace) }
            PillButton(onClick = { copy(context, signIn.code); openPage(context, signIn.url) }) { Text(stringResource(R.string.zuku_sign_in_copy_open)) }
        }
        is ZukuSignIn.PasteHere -> {
            Text(stringResource(R.string.zuku_sign_in_paste, ai.maker))
            PillButton(onClick = { openPage(context, signIn.url) }) { Text(stringResource(R.string.zuku_sign_in_open)) }
            ZukuText(code, stringResource(R.string.zuku_sign_in_code)) { code = it }
            PillButton(enabled = code.isNotBlank(), onClick = { ZukuAiSetup.enterCode(ai, code); code = "" }) { Text(stringResource(R.string.zuku_sign_in_done)) }
        }
        is ZukuSignIn.Failed -> Text(signIn.why, color = MaterialTheme.colorScheme.error)
    }
    PillButtonQuiet(onClick = { ZukuAiSetup.cancelSignIn(ai) }) { Text(stringResource(android.R.string.cancel)) }
}

/** What is chosen now, as one line, and the dialog to change it. */
@Composable
private fun ModelRow(ai: ZukuAi, state: ZukuAiSetup.State) {
    var choosing by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { choosing = true }.padding(vertical = 6.dp)) {
        Text(stringResource(R.string.zuku_model), style = MaterialTheme.typography.labelLarge)
        Text(modelLine(state), color = MaterialTheme.colorScheme.primary)
    }
    if (choosing) ModelDialog(ai) { choosing = false }
}

@Composable
private fun modelLine(state: ZukuAiSetup.State): String {
    val model = state.models.firstOrNull { it.id == state.choice.model }?.label
        ?: state.choice.label.ifEmpty { state.choice.model }.ifEmpty { stringResource(R.string.zuku_model_default) }
    return if (state.choice.effort.isEmpty()) model else "$model, ${effortName(state.choice.effort)}"
}

@Composable
private fun effortName(effort: String): String = when (effort) {
    "minimal" -> stringResource(R.string.zuku_effort_minimal)
    "low" -> stringResource(R.string.zuku_effort_low)
    "medium" -> stringResource(R.string.zuku_effort_medium)
    "high" -> stringResource(R.string.zuku_effort_high)
    "xhigh" -> stringResource(R.string.zuku_effort_xhigh)
    "max" -> stringResource(R.string.zuku_effort_max)
    else -> effort.replaceFirstChar { it.uppercase() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ModelDialog(ai: ZukuAi, onDismiss: () -> Unit) {
    val states by ZukuAiSetup.state.collectAsState()
    val state = states.getValue(ai)
    LaunchedEffect(ai) { ZukuAiSetup.loadModels(ai) }
    val choose = { model: ZukuModel? ->
        // A level the new model does not have would be refused by it, so it goes back to the default.
        val efforts = (model ?: state.models.firstOrNull { it.isDefault })?.efforts.orEmpty()
        ZukuAiSetup.choose(ai, ZukuChoice(model?.id.orEmpty(), state.choice.effort.takeIf { it in efforts }.orEmpty(), model?.label.orEmpty()))
    }
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.zuku_model_title, ai.label)) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.zuku_model), style = MaterialTheme.typography.labelLarge)
                if (state.loadingModels) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                ModelChoice(stringResource(R.string.zuku_model_default), stringResource(R.string.zuku_model_default_body, ai.maker), state.choice.model.isEmpty()) { choose(null) }
                state.models.filter { it.id != "default" }.forEach { model ->
                    ModelChoice(model.label, model.about, state.choice.model == model.id) { choose(model) }
                }
                if (!state.loadingModels && state.models.isEmpty()) Text(stringResource(R.string.zuku_model_none))
                if (state.efforts.isNotEmpty()) {
                    Text(stringResource(R.string.zuku_effort), Modifier.padding(top = 10.dp), style = MaterialTheme.typography.labelLarge)
                    Text(stringResource(R.string.zuku_effort_body), style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (listOf("") + state.efforts).forEach { effort ->
                            FilterChip(
                                selected = state.choice.effort == effort,
                                onClick = { ZukuAiSetup.choose(ai, state.choice.copy(effort = effort)) },
                                label = { Text(if (effort.isEmpty()) stringResource(R.string.zuku_effort_default) else effortName(effort)) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { PillButton(onClick = onDismiss) { Text(stringResource(android.R.string.ok)) } }
    )
}

@Composable
private fun ModelChoice(label: String, about: String, chosen: Boolean, onClick: () -> Unit) = Surface(
    onClick = onClick, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth(),
    color = if (chosen) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
) {
    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        if (about.isNotBlank()) Text(about, style = MaterialTheme.typography.bodySmall)
    }
}

/** The way in for an AI that runs somewhere else: another app, or a computer over USB. */
@Composable
private fun LinkCard() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(ZukuAccess.linkOn) }
    var token by remember { mutableStateOf(ZukuAccess.token) }
    key(on) { SegmentedColumn {
        item {
            SegmentedListItem(
                headlineContent = { Text(stringResource(R.string.zuku_link_on)) },
                supportingContent = { Text(stringResource(R.string.zuku_link_body)) },
                switchState = on,
                onSwitchChange = { on = it; ZukuLink.setLink(context.applicationContext, it) }
            )
        }
        if (on) {
            val url = ZukuLink.url
            val json = """{"mcpServers":{"newzuku":{"type":"http","url":"$url","headers":{"Authorization":"Bearer $token"}}}}"""
            item {
                SegmentedListItem(
                    headlineContent = { Text(stringResource(R.string.zuku_link_copy)) },
                    supportingContent = { Text(url, fontFamily = FontFamily.Monospace) },
                    onClick = { copy(context, json) }
                )
            }
            item {
                SegmentedListItem(
                    headlineContent = { Text(stringResource(R.string.zuku_link_computer)) },
                    supportingContent = { Text("adb forward tcp:${ZukuLink.port} tcp:${ZukuLink.port}", fontFamily = FontFamily.Monospace) },
                    onClick = { copy(context, "adb forward tcp:${ZukuLink.port} tcp:${ZukuLink.port}") }
                )
            }
            item {
                SegmentedListItem(
                    headlineContent = { Text(stringResource(R.string.zuku_link_new_token)) },
                    supportingContent = { Text(stringResource(R.string.zuku_link_new_token_body)) },
                    onClick = { token = ZukuAccess.newToken() }
                )
            }
        }
    } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ZukuChatPage(onBack: () -> Unit, onSetup: () -> Unit, onModule: (String) -> Unit) {
    val chat by ZukuChat.state.collectAsState()
    val actions by ZukuAccess.actions.collectAsState()
    val states by ZukuAiSetup.state.collectAsState()
    val ai = chat.ai ?: return onBack()
    var text by rememberSaveable { mutableStateOf("") }
    var choosing by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    LaunchedEffect(chat.items.size, (chat.items.lastOrNull() as? ZukuChat.Item.Ai)?.text?.length) {
        if (chat.items.isNotEmpty()) list.scrollToItem(chat.items.size)
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        TopAppBar(
            title = {
                Column(Modifier.clickable { choosing = true }) {
                    Text(ai.label, style = MaterialTheme.typography.titleMedium)
                    Text(modelLine(states.getValue(ai)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            },
            windowInsets = watchTopAppBarInsets(),
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.zuku_back)) } },
            actions = {
                if (chat.items.isNotEmpty() && !chat.working) PillButtonQuiet(onClick = { ZukuChat.begin(ai, chat.module) }) { Text(stringResource(R.string.zuku_chat_new)) }
                IconButton(onClick = onSetup) { Icon(Icons.Outlined.Settings, contentDescription = stringResource(R.string.zuku_ai_settings)) }
            }
        )
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(), state = list,
            contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (chat.items.isEmpty()) item { ZukuNote(stringResource(if (chat.module == null) R.string.zuku_chat_hint else R.string.zuku_chat_hint_edit)) }
            items(chat.items) { item ->
                when (item) {
                    is ZukuChat.Item.User -> Row(Modifier.fillMaxWidth().padding(start = 40.dp), horizontalArrangement = Arrangement.End) {
                        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primaryContainer) {
                            Text(item.text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
                        }
                    }
                    is ZukuChat.Item.Ai -> SelectionContainer { Text(item.text, style = MaterialTheme.typography.bodyLarge) }
                    is ZukuChat.Item.Problem -> SelectionContainer { Text(item.text, color = MaterialTheme.colorScheme.error) }
                    is ZukuChat.Item.Did -> actions.firstOrNull { it.id == item.action }?.let { ActionCard(it, onModule) }
                }
            }
            item { if (chat.working) LinearWavyProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp)) }
        }
        Row(
            // The tab bar is not there on this page, so only what the phone itself draws is kept clear.
            Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 16.dp, end = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) { ZukuText(text, stringResource(R.string.zuku_chat_message)) { text = it } }
            if (chat.working) IconButton(onClick = { ZukuChat.stop() }) {
                Icon(Icons.Outlined.Stop, contentDescription = stringResource(R.string.zuku_stop), tint = MaterialTheme.colorScheme.error)
            } else IconButton(enabled = text.isNotBlank(), onClick = { ZukuChat.send(text); text = "" }) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.zuku_chat_send))
            }
        }
    }
    if (choosing) ModelDialog(ai) { choosing = false }
}

/** One thing it did, closed to a line and open to the command and what came back. */
@Composable
private fun ActionCard(action: ZukuAccess.Action, onModule: (String) -> Unit) {
    var open by remember(action.id) { mutableStateOf(false) }
    Surface(
        onClick = { action.module?.let(onModule) ?: run { open = !open } },
        shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(action.title, style = MaterialTheme.typography.bodyMedium)
            val failed = action.state == ZukuAccess.State.FAILED || action.state == ZukuAccess.State.REFUSED
            Text(
                stringResource(
                    when {
                        action.module != null -> R.string.zuku_action_module
                        action.state == ZukuAccess.State.RUNNING -> R.string.zuku_action_running
                        action.state == ZukuAccess.State.OK -> R.string.zuku_action_ok
                        action.state == ZukuAccess.State.REFUSED -> R.string.zuku_action_refused
                        action.state == ZukuAccess.State.STOPPED -> R.string.zuku_action_stopped
                        else -> R.string.zuku_action_failed
                    }
                ),
                style = MaterialTheme.typography.labelMedium,
                color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
            )
            if (open) SelectionContainer {
                Text(
                    listOf(action.detail, action.output).filter { it.isNotBlank() }.joinToString("\n\n"),
                    style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace
                )
            }
        }
    }
}
