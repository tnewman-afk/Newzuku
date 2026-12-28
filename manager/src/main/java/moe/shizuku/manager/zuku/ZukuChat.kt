package moe.shizuku.manager.zuku

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuApplication

/**
 * The conversations with the AI on the phone.
 *
 * They live here and not in a screen, so that the AI goes on working while its person looks at
 * another tab, and so that what it did in the meantime is there on the way back. Any number of them
 * are kept, and one at a time is worked on: there is one phone, and two AIs changing it at once would
 * each be puzzled by what the other does.
 */
object ZukuChat {

    data class State(
        /** The ones that are open: the one on the screen, and the one that is worked on. */
        val talks: Map<String, ZukuTalk> = emptyMap(),
        /** The one on the screen. */
        val shown: String? = null,
        /** The one the AI is working on. */
        val live: String? = null
    ) {
        val talk: ZukuTalk? get() = talks[shown]
        val working: Boolean get() = live != null

        internal fun with(talk: ZukuTalk) = copy(talks = talks + (talk.id to talk))

        internal fun change(id: String?, change: (ZukuTalk) -> ZukuTalk): State {
            val old = talks[id] ?: return this
            val new = change(old)
            return if (new === old) this else with(new)
        }
    }

    private const val IDLE_MS = 10 * 60_000L
    private const val STOP_MS = 5_000L
    private const val SAVE_MS = 3_000L
    private const val FORGET_MS = 2_000L

    /** How often what is being said reaches the screen. More often than this nobody can tell. */
    private const val SAY_MS = 50L

    private val context get() = ShizukuApplication.appContext
    private val current = MutableStateFlow(State())
    val state = current.asStateFlow()

    private fun now() = System.currentTimeMillis()

    // ---- which one is on the screen

    /** Whether somebody is looking at the chat right now. */
    @Volatile
    var onScreen = false

    /** Whether a question of the AI is asked in the chat, instead of over whatever is on the screen. */
    val asksHere: Boolean get() = onScreen && current.value.run { live == null || live == shown }

    /** Puts an empty conversation with [ai] on the screen, about [module] if there is one. */
    fun begin(ai: ZukuAi, module: String? = null) = show(ZukuTalk(ZukuThread(aiId = ai.id, module = module)))

    /** Puts one that was kept on the screen. */
    fun open(thread: ZukuThread) {
        val talk = current.value.talks[thread.id]
        if (talk != null) return show(talk)
        show(ZukuTalk(thread, loaded = false))
        Zuku.scope.launch {
            val items = ZukuThreads.items(thread.id)
            current.update { state ->
                state.change(thread.id) { opened ->
                    // One that cannot be read stays as it is on the disk: what is not loaded is not saved.
                    if (items != null) ZukuTalk.left(opened.thread, items)
                    else opened.copy(items = listOf(ZukuItem.Problem(1, context.getString(R.string.zuku_chat_unreadable))))
                }
            }
        }
    }

    /** The last conversation about [module], or a new one with [ai]. */
    suspend fun openAbout(module: String, ai: ZukuAi) {
        val open = current.value.talks.values.filter { !it.isEmpty && it.thread.isAbout(module) }.maxByOrNull { it.thread.updated }?.thread
        val thread = open ?: ZukuThreads.about(module)
        if (thread != null) open(thread) else begin(ai, module)
    }

    private fun show(talk: ZukuTalk) {
        current.update { state ->
            // What is neither looked at nor worked on is on the disk, and is read again when it is wanted.
            val kept = state.talks.filterKeys { it == state.live }
            state.copy(talks = kept + (talk.id to (kept[talk.id] ?: talk)), shown = talk.id)
        }
        seen()
    }

    /** What was new in the one on the screen has been seen. */
    fun seen() {
        val talk = current.value.talk ?: return
        if (talk.thread.unread && onScreen) change(talk.id) { it.copy(unread = false) }
    }

    /** Another AI for a conversation nothing was said in yet. */
    fun use(ai: ZukuAi) {
        ZukuAiSetup.last = ai
        changeShown { if (it.isEmpty) it.copy(thread = it.thread.copy(aiId = ai.id)) else it }
    }

    /** Makes one that was about a module about nothing in particular. */
    fun aboutNothing() = changeShown { if (it.isEmpty) it.copy(thread = it.thread.copy(module = null)) else it }

    /** Keeps what is being typed. */
    fun draft(text: String) = changeShown { if (it.draft == text) it else it.copy(draft = text) }

    /** Puts [text] where somebody types, to send or to change. */
    fun suggest(text: String) = changeShown { it.copy(draft = text, suggested = it.suggested + 1) }

    private fun changeShown(change: (ZukuTalk) -> ZukuTalk) = current.update { it.change(it.shown, change) }

    // ---- what is kept

    private val saves = ConcurrentHashMap<String, Job>()

    private fun keep(id: String, soon: Boolean = true) {
        if (!soon && saves[id]?.isActive == true) return
        saves.remove(id)?.cancel()
        if (soon) save(id) else saves[id] = Zuku.scope.launch { delay(SAVE_MS); save(id) }
    }

    private fun save(id: String) {
        current.value.talks[id]?.takeIf { it.loaded && !it.isEmpty }?.let { ZukuThreads.save(it.thread, it.items) }
    }

    /** Changes what the list shows of a conversation, whether it is open or not. */
    fun change(id: String, change: (ZukuThread) -> ZukuThread) {
        current.update { state -> state.change(id) { it.copy(thread = change(it.thread)) } }
        if (current.value.talks[id]?.loaded == true) save(id) else ZukuThreads.change(id, change)
    }

    /** Deletes them here, and what the AI's own program kept of them. */
    fun delete(threads: Collection<ZukuThread>) {
        val ids = threads.map { it.id }.toSet()
        if (current.value.live in ids) over(current.value.live!!)
        val before = current.value
        val said = threads.mapNotNull { before.talks[it.id]?.thread?.conversation ?: it.conversation }
        ids.forEach { saves.remove(it)?.cancel() }
        if (session?.talk in ids) leave()
        current.update { it.copy(talks = it.talks - ids) }
        before.talk?.takeIf { it.id in ids }?.let { begin(it.thread.ai) }
        ZukuThreads.delete(ids)
        // A program that was just ended may still be writing its record.
        Zuku.scope.launch { delay(FORGET_MS); ZukuAiSession.forget(said) }
    }

    // ---- what is going on

    /** A program that is running, and the conversation it has. */
    private class Open(val talk: String, val ai: ZukuAiSession, val events: Events)

    /** One message and the answer to it. */
    private class Round(val talk: String, val text: String) {
        /** Whether the program was asked to go on with a conversation it should know. */
        var resumed = false

        /** Whether it turned out not to know it. It is told what was said, once. */
        var forgotten = false

        @Volatile
        var heard = false
    }

    private val turn = Mutex()

    @Volatile
    private var session: Open? = null
    private var round: Job? = null
    private var idle: Job? = null

    init {
        Zuku.scope.launch {
            var seen = 0L
            ZukuAccess.actions.collect { actions ->
                val fresh = actions.filter { it.id > seen }
                fresh.lastOrNull()?.let { seen = it.id }
                val byId = actions.associateBy { it.id }
                if (fresh.isNotEmpty()) session?.events?.flush()
                current.update { state ->
                    val known = state.talks.keys.fold(state) { all, id -> all.change(id) { it.follows(byId) } }
                    if (fresh.isEmpty()) known else known.change(known.live) { it.does(fresh, now()) }
                }
                current.value.live?.let { keep(it, soon = false) }
            }
        }
    }

    /** Says [text] in the conversation on the screen. False when it cannot be said now. */
    fun send(text: String): Boolean {
        val said = text.trim()
        if (said.isEmpty()) return false
        var id: String? = null
        current.update { state ->
            val talk = state.talk?.takeIf { it.loaded && !state.working }
            id = talk?.id
            if (talk == null) state else state.with(talk.asks(said, now(), ZukuWords.doing(talk.thread.ai))).copy(live = talk.id)
        }
        val talk = id ?: return false
        ZukuAiSetup.last = current.value.talks[talk]?.thread?.ai
        keep(talk)
        idle?.cancel()
        answer(Round(talk, said))
        return true
    }

    private fun answer(what: Round) {
        round = Zuku.scope.launch {
            try {
                turn.withLock {
                    val talk = current.value.talks[what.talk] ?: return@withLock
                    val choice = ZukuAiSetup.of(talk.thread.ai).choice
                    if (session?.let { it.talk != talk.id || !it.ai.canUse(choice) } == true) leave()
                    val before = StringBuilder()
                    val open = session ?: start(what, talk, choice, before)
                    open.events.round = what
                    open.ai.send("$before${what.text}", choice)
                }
            } catch (e: CancellationException) {
                if (e is TimeoutCancellationException) failed(what.talk, context.getString(R.string.zuku_ai_no_answer)) else throw e
            } catch (e: Exception) {
                failed(what.talk, e.message ?: e.toString())
            }
        }
    }

    /** Starts the program for [talk], and puts in [before] what it has to be told first. */
    private suspend fun start(what: Round, talk: ZukuTalk, choice: ZukuChoice, before: StringBuilder): Open {
        if (!ZukuLink.open(context, "chat")) throw IOException(context.getString(R.string.zuku_link_failed))
        val events = Events(talk.id, what)
        val known = talk.thread.conversation.takeUnless { what.forgotten }
        what.resumed = known != null
        var made: ZukuAiSession? = null
        try {
            // Stopped in the middle of this, the program would be there with nobody who knows of it.
            withContext(NonCancellable) {
                made = try {
                    ZukuAiSession.start(talk.thread.ai, events, PROMPT, choice, known)
                } catch (e: IOException) {
                    if (known == null || e.message == ZukuRunner.NO_SHIZUKU) throw e
                    what.forgotten = true
                    what.resumed = false
                    ZukuAiSession.start(talk.thread.ai, events, PROMPT, choice, null)
                }
            }
            currentCoroutineContext().ensureActive()
        } catch (e: CancellationException) {
            events.over = true
            made?.close()
            throw e
        }
        val ai = made!!
        if (!what.resumed) {
            talk.thread.module?.let { before.append("This is about the Zuku Module with the id \"$it\". Read it with get_module, and save your version with that id.\n\n") }
            before.append(talk.recap())
        }
        return Open(talk.id, ai, events).also { session = it }
    }

    private fun failed(id: String, why: String) {
        leave()
        end(id, why)
    }

    private fun end(id: String, problem: String?) {
        current.update { state ->
            if (state.live != id) return@update state
            val ended = state.change(id) { talk -> talk.ends(problem, now(), ZukuWords.done(talk.thread.ai)) }.copy(live = null)
            if (onScreen && state.shown == id) ended
            else ended.change(id) { it.copy(thread = it.thread.copy(unread = true)) }
        }
        keep(id)
    }

    /**
     * Ends what it is doing now. The conversation stays, and the next message goes on with it. It is
     * asked to stop first, because then it knows that it was. Asked a second time it is not waited for.
     */
    fun stop() {
        val id = current.value.live ?: return
        val again = current.value.talks[id]?.work?.stopping == true
        current.update { state -> state.change(id) { talk -> talk.copy(work = talk.work?.copy(stopping = true)) } }
        round?.cancel()
        ZukuAccess.stopAll()
        val open = session?.takeIf { it.talk == id }
        if (again || open == null) return over(id)
        val began = current.value.talks[id]?.work?.began
        Zuku.scope.launch {
            if (open.ai.interrupt()) delay(STOP_MS)
            if (current.value.live == id && current.value.talks[id]?.work?.began == began) over(id)
        }
    }

    /** Ends it whatever it is doing. */
    private fun over(id: String) {
        round?.cancel()
        current.update { state -> state.change(id) { talk -> talk.copy(work = talk.work?.copy(stopping = true)) } }
        leave()
        end(id, null)
    }

    /** Ends the program. What was said is kept by it on the phone and can be taken up again. */
    @Synchronized
    private fun leave() {
        idle?.cancel()
        session?.let {
            session = null
            // It may still have something to say while it ends, and that is not about what comes next.
            it.events.flush()
            it.events.over = true
            remember(it)
            it.ai.close()
        }
        ZukuLink.close(context, "chat")
    }

    private fun remember(open: Open) {
        val name = open.ai.conversation ?: return
        current.update { state ->
            state.change(open.talk) { if (it.thread.conversation == name) it else it.copy(thread = it.thread.copy(conversation = name)) }
        }
    }

    private class Events(val talk: String, @Volatile var round: Round) : ZukuAiEvents {

        /** Whether this is a session that was left. */
        @Volatile
        var over = false

        private val waiting = StringBuilder()
        private var thinking = false
        private var later: Job? = null

        private fun take(more: String, thought: Boolean) {
            if (over) return
            round.heard = true
            synchronized(waiting) {
                if (thinking != thought || (thought && more.isEmpty())) flush()
                thinking = thought
                waiting.append(more)
                if (thought && more.isEmpty()) current.update { state -> state.change(talk) { it.thinks("", now()) } }
                if (later?.isActive != true) later = Zuku.scope.launch { delay(SAY_MS); flush() }
            }
        }

        /** Hands over what was said since the last time. */
        fun flush() = synchronized(waiting) {
            if (waiting.isEmpty()) return@synchronized
            val more = waiting.toString()
            waiting.setLength(0)
            current.update { state -> state.change(talk) { if (thinking) it.thinks(more, now()) else it.says(more, now()) } }
            keep(talk, soon = false)
        }

        override fun text(more: String) = take(more, thought = false)
        override fun thought(more: String) = take(more, thought = true)

        override fun paragraph() {
            if (over) return
            flush()
            current.update { state -> state.change(talk) { it.paragraph(now()) } }
        }

        override fun tokens(more: Long) {
            if (!over) current.update { state -> state.change(talk) { it.counts(more) } }
        }

        override fun finished(problem: String?, lost: Boolean) {
            if (over || current.value.live != talk) return
            if (lost && again()) return
            round.heard = true
            flush()
            session?.takeIf { it.events === this }?.let(::remember)
            end(talk, problem)
            idle?.cancel()
            // A program that waits for the next message takes a few hundred megabytes to do it.
            idle = Zuku.scope.launch { delay(IDLE_MS); if (!current.value.working) { leave(); keep(talk) } }
        }

        override fun ended(why: String) {
            if (over) return
            flush()
            over = true
            if (current.value.live != talk) {
                if (session?.events === this) leave()
                return
            }
            if (!again()) failed(talk, why)
        }

        /**
         * Asks once more, when it did not know the conversation it was to go on with. What was said is
         * still here to tell it. False when that is not what happened, or it is not wanted any more.
         */
        private fun again(): Boolean {
            val what = round
            if (!what.resumed || what.heard || current.value.talks[talk]?.work?.stopping == true) return false
            what.forgotten = true
            over = true
            leave()
            answer(what)
            return true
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
