package moe.shizuku.manager.ui.chat

import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.shizuku.manager.R
import moe.shizuku.manager.ui.component.televisionTextInput
import moe.shizuku.manager.zuku.ZukuAccess
import moe.shizuku.manager.zuku.ZukuChat
import moe.shizuku.manager.zuku.ZukuHand
import moe.shizuku.manager.zuku.ZukuTalk

private val BoxShape = RoundedCornerShape(28.dp)

private enum class Action { SEND, STOP, SPEAK }

/** Where a message is written. [full] is whether the AI may do things without asking. */
@Composable
internal fun Composer(talk: ZukuTalk, busyElsewhere: Boolean, full: Boolean, onAccess: () -> Unit) {
    val colors = Chat.colors
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var field by rememberSaveable(talk.id, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(talk.draft, TextRange(talk.draft.length)))
    }
    // What is typed is kept from here and never read back: it would arrive late, and undo the letters
    // typed since. Only an idea that was tapped, or what was said to the microphone, comes in.
    var taken by rememberSaveable(talk.id) { mutableIntStateOf(talk.suggested) }
    LaunchedEffect(talk.suggested) {
        if (talk.suggested == taken) return@LaunchedEffect
        taken = talk.suggested
        field = TextFieldValue(talk.draft, TextRange(talk.draft.length))
    }
    val noVoice = stringResource(R.string.zuku_chat_no_voice)
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { answer ->
        answer.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let {
            ZukuChat.suggest("${field.text.trimEnd()} $it".trim())
        }
    }
    val canSend = field.text.isNotBlank() && !talk.working && !busyElsewhere && talk.loaded

    Column(
        Modifier.fillMaxWidth().clip(BoxShape).background(colors.raised)
            .border(1.dp, if (field.text.isEmpty()) colors.line else colors.strong, BoxShape)
    ) {
        BasicTextField(
            field, { field = it; ZukuChat.draft(it.text) },
            Modifier.fillMaxWidth().heightIn(max = 190.dp).televisionTextInput(BoxShape)
                .padding(start = 19.dp, end = 19.dp, top = 15.dp, bottom = 6.dp),
            textStyle = ChatType.body.copy(color = colors.text), cursorBrush = SolidColor(colors.accent),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            decorationBox = { inner ->
                Box {
                    if (field.text.isEmpty()) Text(
                        when {
                            talk.thread.module != null && talk.isEmpty -> stringResource(R.string.zuku_chat_ask_change)
                            talk.isEmpty -> stringResource(R.string.zuku_chat_ask_new)
                            else -> stringResource(R.string.zuku_chat_reply, talk.thread.ai.label)
                        },
                        style = ChatType.body, color = colors.subtle, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    inner()
                }
            }
        )
        Row(Modifier.fillMaxWidth().padding(start = 9.dp, end = 7.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            val tint = if (full) colors.warn else colors.muted
            Row(
                Modifier.clip(Pill).clickable(onClick = onAccess).padding(horizontal = 10.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                ChatIcon(ChatIcons.shield, tint = tint, size = 16.dp)
                Text(stringResource(if (full) R.string.zuku_chat_full else R.string.zuku_chat_asks), style = ChatType.small, color = tint, maxLines = 1)
            }
            Box(Modifier.weight(1f))
            AnimatedContent(
                when {
                    talk.working -> Action.STOP
                    field.text.isNotBlank() -> Action.SEND
                    else -> Action.SPEAK
                },
                transitionSpec = {
                    (scaleIn(spring(stiffness = 900f), 0.7f) + fadeIn()) togetherWith (scaleOut(targetScale = 0.7f) + fadeOut())
                },
                label = "send"
            ) { action ->
                when (action) {
                    Action.SEND -> ChatIconButton(
                        ChatIcons.up, stringResource(R.string.zuku_chat_send), tint = colors.page, size = 20.dp, box = 42.dp,
                        fill = if (canSend) colors.text else colors.strong, enabled = canSend
                    ) {
                        if (ZukuChat.send(field.text)) {
                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                            field = TextFieldValue()
                        }
                    }
                    Action.STOP -> ChatIconButton(
                        ChatIcons.stop, stringResource(R.string.zuku_stop), tint = colors.page, size = 22.dp, box = 42.dp, fill = colors.text
                    ) { ZukuChat.stop() }
                    Action.SPEAK -> ChatIconButton(ChatIcons.mic, stringResource(R.string.zuku_chat_speak), tint = colors.muted, box = 42.dp) {
                        val listen = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        runCatching { voice.launch(listen) }.onFailure { Toast.makeText(context, noVoice, Toast.LENGTH_SHORT).show() }
                    }
                }
            }
        }
    }
}

/** Takes the composer's place while the AI waits to be told whether it may. */
@Composable
internal fun AskPanel(question: ZukuAccess.Question) {
    val colors = Chat.colors
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(question) { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
    Column(
        Modifier.fillMaxWidth().clip(BoxShape).background(colors.raised).border(1.dp, colors.warn.copy(alpha = 0.5f), BoxShape).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            ChatIcon(ChatIcons.shield, tint = colors.warn, size = 20.dp)
            Text(question.text, style = ChatType.head)
        }
        SelectionContainer(
            Modifier.fillMaxWidth().heightIn(max = 240.dp).clip(RoundedCornerShape(14.dp)).background(colors.page)
                .verticalScroll(rememberScrollState()).padding(14.dp)
        ) { Text(question.command, style = ChatType.mono) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Only a finger may say yes: see ZukuHand. Anybody may say no.
            val hand = remember(question) { ZukuHand() }
            ChatButton(stringResource(R.string.zuku_ask_refuse), Modifier.weight(1f), Fill.QUIET) { question.answer.complete(false) }
            ChatButton(stringResource(R.string.zuku_ask_allow), Modifier.weight(1.3f).then(hand.modifier)) {
                hand.only(context) { question.answer.complete(true) }
            }
        }
    }
}
