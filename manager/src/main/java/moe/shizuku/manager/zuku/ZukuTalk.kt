package moe.shizuku.manager.zuku

/**
 * An open conversation: what was said in it, and what is going on in it now.
 *
 * Nothing here waits, asks or draws. Each function is one thing that can happen, and gives back the
 * conversation as it is afterwards.
 */
data class ZukuTalk(
    val thread: ZukuThread,
    val items: List<ZukuItem> = emptyList(),
    /** False while what was said before is still being read. */
    val loaded: Boolean = true,
    /** What the AI is doing, or null while it is the person's turn. */
    val work: Work? = null,
    /** What was typed and not sent yet, for when somebody comes back to it. */
    val draft: String = "",
    /** Goes up when [draft] was put there by something else than the keyboard. */
    val suggested: Int = 0,
    private val apart: Boolean = true
) {
    data class Work(
        val began: Long,
        /** What the line under the conversation says it is doing. */
        val word: String,
        val tokens: Long = 0,
        val stopping: Boolean = false
    )

    val id: String get() = thread.id
    val working: Boolean get() = work != null
    val isEmpty: Boolean get() = items.isEmpty()

    private fun plus(item: (Long) -> ZukuItem) = copy(items = items + item((items.lastOrNull()?.id ?: 0) + 1))

    private fun last(item: ZukuItem) = copy(items = items.dropLast(1) + item)

    /** The person says [text], and it begins. */
    fun asks(text: String, now: Long, word: String): ZukuTalk = plus { ZukuItem.User(it, text) }.copy(
        thread = thread.copy(title = thread.title.ifEmpty { title(text) }, updated = now, unread = false),
        work = Work(now, word), draft = "", apart = true
    )

    /** The AI says [more]. */
    fun says(more: String, now: Long): ZukuTalk {
        if (!working || more.isEmpty()) return this
        val last = items.lastOrNull()
        if (last is ZukuItem.Ai && !apart) return last(last.copy(text = last.text + more))
        // Blank lines before anything was said are the space around a tool, and not a message.
        if (more.isBlank()) return this
        return thought(now).plus { ZukuItem.Ai(it, more.trimStart()) }.copy(apart = false)
    }

    /** It thinks [more], which is empty when it only just began to. */
    fun thinks(more: String, now: Long): ZukuTalk {
        if (!working) return this
        val last = items.lastOrNull()
        return if (last is ZukuItem.Thought && last.ms == 0L) last(last.copy(text = last.text + more))
        else plus { ZukuItem.Thought(it, more, now) }.copy(apart = true)
    }

    /** It is done thinking. What it kept to itself is not kept. */
    private fun thought(now: Long): ZukuTalk {
        val last = items.lastOrNull() as? ZukuItem.Thought ?: return this
        if (last.ms != 0L) return this
        return if (last.text.isBlank()) copy(items = items.dropLast(1)) else last(last.copy(ms = (now - last.began).coerceAtLeast(1)))
    }

    /** What comes next is not more of the last thing. */
    fun paragraph(now: Long): ZukuTalk = thought(now).copy(apart = true)

    fun counts(tokens: Long): ZukuTalk = if (work == null) this else copy(work = work.copy(tokens = work.tokens + tokens))

    /** It did [fresh] things to the phone. */
    fun does(fresh: List<ZukuAccess.Action>, now: Long): ZukuTalk =
        fresh.fold(paragraph(now)) { talk, action -> talk.plus { ZukuItem.Did(it, action) } }

    /** How the things it did are going, by their id. */
    fun follows(actions: Map<Long, ZukuAccess.Action>): ZukuTalk {
        var wrote = thread.wrote
        var changed = false
        val now = items.map { item ->
            val news = (item as? ZukuItem.Did)?.takeIf { it.action.state == ZukuAccess.State.RUNNING }?.let { actions[it.action.id] }
            if (news == null || news == (item as ZukuItem.Did).action) return@map item
            changed = true
            news.module?.let { wrote = wrote - it + it }
            item.copy(action = news)
        }
        return if (changed) copy(items = now, thread = thread.copy(wrote = wrote)) else this
    }

    /** It is the person's turn again: it is done, or something went wrong, or it was stopped. */
    fun ends(problem: String?, now: Long, word: String): ZukuTalk {
        val done = work ?: return this
        val rest = settled(now)
        val said = if (problem == null || done.stopping) rest else rest.plus { ZukuItem.Problem(it, problem) }
        val end = if (problem != null && !done.stopping) said
        else said.plus { ZukuItem.End(it, now - done.began, done.tokens, word, done.stopping) }
        return end.copy(work = null, apart = true, thread = thread.copy(updated = now))
    }

    /** Nothing is still running that nobody will hear of again. */
    private fun settled(now: Long): ZukuTalk = thought(now).let { talk ->
        talk.copy(items = talk.items.map { item ->
            if (item is ZukuItem.Did && item.action.state == ZukuAccess.State.RUNNING) {
                item.copy(action = item.action.copy(state = ZukuAccess.State.STOPPED))
            } else item
        })
    }

    /**
     * What was said, for an AI that has no memory of it: its own record of it is gone, or it never
     * had one. The last message is left out, because that is the one it is about to be given.
     */
    fun recap(): String {
        val before = items.dropLastWhile { it !is ZukuItem.User }.dropLast(1)
        if (before.none { it is ZukuItem.Ai || it is ZukuItem.Did }) return ""
        val lines = before.mapNotNull { item ->
            when (item) {
                is ZukuItem.User -> "Person: ${item.text}"
                is ZukuItem.Ai -> "You: ${item.text}"
                is ZukuItem.Did -> "(You did: ${item.action.title}${item.action.module?.let { ", module id \"$it\"" }.orEmpty()})"
                else -> null
            }
        }
        val whole = lines.joinToString("\n\n")
        val kept = if (whole.length <= RECAP) whole else "…" + whole.takeLast(RECAP)
        return "This conversation went on before, and you no longer have your own record of it. This is what was said:\n\n" +
            "$kept\n\nEnd of what was said before. The person now says:\n\n"
    }

    companion object {
        private const val RECAP = 24_000
        private const val TITLE = 52

        /** The first line somebody wrote, cut between words. */
        fun title(text: String): String {
            val line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
            if (line.length <= TITLE) return line
            val cut = line.take(TITLE)
            return cut.take(cut.lastIndexOf(' ').takeIf { it > TITLE / 2 } ?: TITLE).trimEnd(' ', ',', '.', ';', ':') + "…"
        }

        /** A conversation as it was left, with nothing in it that seems to be going on still. */
        fun left(thread: ZukuThread, items: List<ZukuItem>): ZukuTalk = ZukuTalk(thread, items).settled(0)
    }
}
