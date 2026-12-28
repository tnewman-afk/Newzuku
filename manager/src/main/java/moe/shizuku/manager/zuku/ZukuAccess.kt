package moe.shizuku.manager.zuku

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.InputEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.start.StopGuard
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.theme.ShizukuTheme
import moe.shizuku.manager.utils.AppLocale
import moe.shizuku.manager.utils.createChannelCompat

/**
 * What an AI that is connected to Shizuku may do, and what it has done.
 *
 * With full access it runs what it likes, because finding out how one particular phone works takes
 * dozens of small commands and nobody reads the fortieth question. What makes that bearable is
 * that every one of them is on the screen as it happens and can be stopped, and that one thing is
 * asked about whatever the setting: a command that ends the Shizuku service.
 */
object ZukuAccess {

    private const val PREFS = "zuku_ai"
    private const val CHANNEL = "zuku_ask"
    private const val ASK_ID = 1462
    private const val ASK_MS = 120_000L
    private const val KEPT = 300

    private val context get() = ShizukuApplication.appContext
    private val prefs get() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Whether commands run without a question each. */
    var full: Boolean
        get() = prefs.getBoolean("full", true)
        set(value) = prefs.edit().putBoolean("full", value).apply()

    /** Whether programs outside this app may connect, with the token. */
    var linkOn: Boolean
        get() = prefs.getBoolean("link", false)
        set(value) = prefs.edit().putBoolean("link", value).apply()

    val token: String
        get() = prefs.getString("token", null) ?: newToken()

    /** Every program that had the old one has to be given this one. */
    fun newToken(): String = randomToken().also { prefs.edit().putString("token", it).apply() }

    fun randomToken(): String = ByteArray(32).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }

    // ---- what it did

    @Serializable
    enum class State { RUNNING, OK, FAILED, REFUSED, STOPPED }

    @Serializable
    data class Action(
        val id: Long,
        val title: String,
        val detail: String = "",
        val output: String = "",
        val state: State = State.RUNNING,
        /** The module this action wrote, to open from here. */
        val module: String? = null,
        val began: Long = System.currentTimeMillis(),
        /** How long it took, once it is over. */
        val ms: Long = 0
    )

    /** From the clock, so that no two have the same one: conversations keep them for longer than this process lives. */
    private val ids = AtomicLong(System.currentTimeMillis())
    private val log = MutableStateFlow<List<Action>>(emptyList())
    val actions = log.asStateFlow()

    private val running = ConcurrentHashMap<Long, Job>()

    /** Does [work] where it can be seen and stopped. */
    internal suspend fun <T> record(title: String, detail: String, work: suspend (Long) -> T): T {
        val id = ids.incrementAndGet()
        log.update { (it + Action(id, title, detail)).takeLast(KEPT) }
        currentCoroutineContext()[Job]?.let { running[id] = it }
        try {
            return work(id)
        } catch (e: CancellationException) {
            finish(id, State.STOPPED, "")
            throw e
        } finally {
            running.remove(id)
            // Whoever finished it said how. Nobody did when it fell over.
            log.update { list -> list.map { if (it.id == id && it.state == State.RUNNING) it.copy(state = State.FAILED) else it } }
        }
    }

    /** Shows something a program does by itself. Whoever calls this says how it ended with [finish]. */
    internal fun began(title: String, detail: String): Long = ids.incrementAndGet().also { id ->
        log.update { (it + Action(id, title, detail)).takeLast(KEPT) }
    }

    internal fun finish(id: Long, state: State, output: String, module: String? = null) = log.update { list ->
        list.map {
            if (it.id == id) it.copy(state = state, output = output.take(8000), module = module, ms = System.currentTimeMillis() - it.began)
            else it
        }
    }

    /** Whether something it was asked for is being done at this moment. */
    val busy: Boolean get() = running.isNotEmpty()

    fun stopAll() {
        question.value?.answer?.complete(false)
        running.values.forEach { it.cancel() }
    }

    // ---- asking

    class Question(val text: String, val command: String, val answer: CompletableDeferred<Boolean>)

    private val question = MutableStateFlow<Question?>(null)
    val pending = question.asStateFlow()
    private val oneAtATime = Mutex()

    /** Whether [command] may run: at once with full access, and after a question otherwise. */
    suspend fun allows(command: String): Boolean = when {
        StopGuard.commandStops(command, context.packageName) -> ask(R.string.zuku_ask_stop, command)
        full -> true
        else -> ask(R.string.zuku_ask_command, command)
    }

    /** Whether a program may touch a file with a tool of its own. It goes by the same setting. */
    suspend fun allowsFile(what: String): Boolean = full || ask(R.string.zuku_ask_file, what)

    suspend fun allowsStopping(what: String): Boolean = ask(R.string.zuku_ask_stop, what)

    private suspend fun ask(text: Int, command: String): Boolean = oneAtATime.withLock {
        val asked = Question(context.getString(text), command, CompletableDeferred())
        question.value = asked
        if (!ZukuChat.asksHere) show(asked)
        try {
            // Nobody there is a no.
            withTimeoutOrNull(ASK_MS) { asked.answer.await() } == true
        } finally {
            question.value = null
            context.getSystemService(NotificationManager::class.java)?.cancel(ASK_ID)
        }
    }

    /** Somebody left the chat without an answer to the question in it, so it goes after them. */
    fun remind() {
        question.value?.let(::show)
    }

    private fun show(asked: Question) {
        val intent = Intent(context, ZukuAskActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        // Opens at once while the app is on screen. Behind another app Android drops it, and the
        // notification is the way there.
        runCatching { context.startActivity(intent) }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createChannelCompat(CHANNEL, context.getString(R.string.zuku_ask_channel), NotificationManager.IMPORTANCE_HIGH)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_zuku)
            .setContentTitle(asked.text)
            .setContentText(asked.command)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setTimeoutAfter(ASK_MS)
            .setContentIntent(
                PendingIntent.getActivity(context, ASK_ID, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            )
            .build()
        runCatching { manager.notify(ASK_ID, notification) }
    }
}

/**
 * Tells a press by a person from one by a program.
 *
 * An AI with the run of the shell can press buttons with `input tap`, and the buttons that decide
 * about the AI are not for it to press. Android gives what a program injects no device of its own,
 * and a finger always comes from a screen. It is asked on the button itself: a dialog is a window
 * of its own, and the activity under it never hears of a press there.
 */
class ZukuHand {
    private var injected = false

    /** Goes on the button, and sees each press before the button does. */
    @OptIn(ExperimentalComposeUiApi::class)
    val modifier: Modifier = Modifier
        .pointerInteropFilter { note(it); false }
        .onPreviewKeyEvent { note(it.nativeKeyEvent); false }

    private fun note(event: InputEvent) {
        injected = event.deviceId <= 0
    }

    /** Does [action] for a person. For a program it says why not, and does nothing. */
    fun only(context: Context, action: () -> Unit) {
        // A screen reader presses without any event at all, and that is a person too.
        val program = injected
        injected = false
        if (program) Toast.makeText(context, R.string.zuku_by_hand_only, Toast.LENGTH_LONG).show() else action()
    }
}

/** The question itself, over whatever is on the screen. */
class ZukuAskActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val asked by ZukuAccess.pending.collectAsState()
            val question = asked
            LaunchedEffect(question) { if (question == null) finish() }
            if (question == null) return@setContent
            ShizukuTheme {
                AppAlertDialog(
                    // Only a button is an answer: a tap beside the dialog would be a no by accident.
                    onDismissRequest = {},
                    title = { Text(question.text) },
                    text = {
                        Column(
                            Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            SelectionContainer {
                                Text(question.command, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                            }
                        }
                    },
                    confirmButton = {
                        val hand = remember(question) { ZukuHand() }
                        PillButton(modifier = hand.modifier, onClick = { hand.only(this@ZukuAskActivity) { question.answer.complete(true) } }) { Text(stringResource(R.string.zuku_ask_allow)) }
                    },
                    dismissButton = {
                        PillButtonQuiet(onClick = { question.answer.complete(false) }) { Text(stringResource(R.string.zuku_ask_refuse)) }
                    }
                )
            }
        }
    }
}
