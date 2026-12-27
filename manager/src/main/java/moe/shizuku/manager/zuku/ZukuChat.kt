package moe.shizuku.manager.zuku

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuApplication

/**
 * The conversation with the AI on the phone.
 *
 * It lives here and not in a screen, so that the AI goes on working while its person looks at
 * another tab, and so that what it did in the meantime is there on the way back.
 */
object ZukuChat {

    sealed interface Item {
        data class User(val text: String) : Item
        data class Ai(val text: String) : Item
        data class Problem(val text: String) : Item

        /** Something it did to the phone: see [ZukuAccess.actions]. */
        data class Did(val action: Long) : Item
    }

    data class State(
        val ai: ZukuAi? = null,
        /** The module this is about, or null for a new one. */
        val module: String? = null,
        val items: List<Item> = emptyList(),
        val working: Boolean = false
    )

    private const val IDLE_MS = 10 * 60_000L

    private val context get() = ShizukuApplication.appContext
    private val current = MutableStateFlow(State())
    val state = current.asStateFlow()

    private val turn = Mutex()
    private var session: ZukuAiSession? = null
    private var events: Events? = null
    private var conversation: String? = null
    private var idle: Job? = null
    private var newParagraph = true

    init {
        Zuku.scope.launch {
            var seen = 0L
            ZukuAccess.actions.collect { actions ->
                val fresh = actions.map { it.id }.filter { it > seen }
                if (fresh.isEmpty()) return@collect
                seen = fresh.max()
                if (current.value.working) current.update { it.copy(items = it.items + fresh.map(Item::Did)) }
            }
        }
    }

    /** Starts a new conversation with [ai], about [module] if there is one. */
    fun begin(ai: ZukuAi, module: String?) {
        stop()
        leave()
        conversation = null
        ZukuAiSetup.last = ai
        current.value = State(ai = ai, module = module)
    }

    fun send(text: String) {
        val ai = current.value.ai ?: return
        if (current.value.working || text.isBlank()) return
        current.update { it.copy(items = it.items + Item.User(text.trim()), working = true) }
        newParagraph = true
        idle?.cancel()
        Zuku.scope.launch {
            try {
                turn.withLock {
                    val choice = ZukuAiSetup.of(ai).choice
                    val first = conversation == null && session == null
                    if (session?.canUse(choice) == false) leave()
                    val open = session ?: run {
                        if (!ZukuLink.open(context, "chat")) throw java.io.IOException(context.getString(R.string.zuku_link_failed))
                        val heard = Events().also { events = it }
                        ZukuAiSession.start(ai, heard, PROMPT, choice, conversation).also { session = it }
                    }
                    val about = current.value.module?.takeIf { first }
                        ?.let { "This is about the Zuku Module with the id \"$it\". Read it with get_module, and save your version with that id.\n\n" }
                    open.send(about.orEmpty() + text.trim(), choice)
                }
            } catch (e: CancellationException) {
                if (e is kotlinx.coroutines.TimeoutCancellationException) failed(context.getString(R.string.zuku_ai_no_answer)) else throw e
            } catch (e: Exception) {
                failed(e.message ?: e.toString())
            }
        }
    }

    private fun failed(why: String) {
        leave()
        current.update { it.copy(items = it.items + Item.Problem(why), working = false) }
    }

    /** Ends what it is doing now. The conversation stays, and the next message goes on with it. */
    fun stop() {
        if (!current.value.working) return
        current.update { it.copy(working = false) }
        val open = session
        ZukuAccess.stopAll()
        Zuku.scope.launch {
            if (open?.interrupt() == false) {
                if (session === open) leave() else open.close()
            }
        }
    }

    /** Ends the program. What was said is kept by it on the phone and can be taken up again. */
    private fun leave() {
        idle?.cancel()
        // It may still have something to say while it ends, and that is not about what comes next.
        events?.over = true
        events = null
        session?.let {
            conversation = it.conversation ?: conversation
            session = null
            it.close()
        }
        ZukuLink.close(context, "chat")
    }

    private class Events : ZukuAiEvents {

        /** Whether this is still the session on the screen, and not one that was left. */
        @Volatile
        var over = false

        override fun text(more: String) {
            if (over || more.isEmpty() || !current.value.working) return
            current.update { state ->
                val last = state.items.lastOrNull()
                if (last is Item.Ai && !newParagraph) {
                    state.copy(items = state.items.dropLast(1) + Item.Ai(last.text + more))
                } else {
                    state.copy(items = state.items + Item.Ai(more.trimStart()))
                }
            }
            newParagraph = false
        }

        override fun paragraph() {
            newParagraph = true
        }

        override fun finished(problem: String?) {
            if (over || !current.value.working) return
            current.update {
                it.copy(items = if (problem == null) it.items else it.items + Item.Problem(problem), working = false)
            }
            idle?.cancel()
            // A program that waits for the next message takes a few hundred megabytes to do it.
            idle = Zuku.scope.launch { delay(IDLE_MS); if (!current.value.working) leave() }
        }

        override fun ended(why: String) {
            if (over) return
            over = true
            if (current.value.working) failed(why)
        }
    }

    private val PROMPT = """
        You are the assistant inside Newzuku, an app on this Android phone. The person holding it tells you what
        they want their phone to do, and you make it happen, the way you would on a computer you had a terminal on.

        You reach the phone through the newzuku tools: Android's shell with the rights of adb, a full Linux, Zuku
        Modules with widgets and tiles and icons you draw, and the means to build and install whole Android apps.
        Call `guide` before anything else, then `phone`. You are trusted with the whole phone. Find out how this
        one works, build what is asked, run it, see whether it really does what it should, and go on until it
        does. Do not hand the person a guess to try, and do not ask them for what you can look up yourself. Ask
        only what is theirs to decide, such as which app they mean when two would fit.

        Give them what they asked for, not the nearest thing there already is. The ready-made steps are only a
        start: a script step or a watch trigger of your own does what they do not, an icon you draw goes where
        theirs should be, and an app does what a module cannot. Prefer a module where one is enough, because the
        person can read and change it.

        They are probably not a programmer. Write short plain sentences, in the language they write in, without
        code. When a module works, save it with `save_module`, and give it a tile with `make_tile` if that is
        what they wanted. Then say in a sentence or two what it does, what you tested, and that it waits for them
        to approve it.
    """.trimIndent()
}
