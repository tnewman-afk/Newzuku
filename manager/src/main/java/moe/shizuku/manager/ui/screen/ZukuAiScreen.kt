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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.ui.chat.ChatTheme
import moe.shizuku.manager.ui.chat.ModelSheet
import moe.shizuku.manager.ui.chat.effortName
import moe.shizuku.manager.ui.chat.modelName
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
import moe.shizuku.manager.zuku.ZukuHand
import moe.shizuku.manager.zuku.ZukuLink
import moe.shizuku.manager.zuku.ZukuLinux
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
                        if (wanted && (ZukuAccess.busy || ZukuChat.state.value.working)) hand.only(context, change) else change()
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
    if (choosing) ChatTheme { ModelSheet(ai, { choosing = false }) }
}

@Composable
private fun modelLine(state: ZukuAiSetup.State): String =
    if (state.choice.effort.isEmpty()) modelName(state) else "${modelName(state)}, ${effortName(state.choice.effort)}"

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
