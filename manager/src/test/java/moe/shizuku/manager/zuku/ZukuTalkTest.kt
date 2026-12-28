package moe.shizuku.manager.zuku

import java.io.File
import moe.shizuku.manager.ui.chat.ChatEntry
import moe.shizuku.manager.ui.chat.chatEntries
import moe.shizuku.manager.ui.chat.parts
import moe.shizuku.manager.ui.chat.written
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ZukuTalkTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun talk(module: String? = null) = ZukuTalk(ZukuThread(id = "a", aiId = "claude", module = module))

    private fun action(id: Long, state: ZukuAccess.State = ZukuAccess.State.RUNNING, module: String? = null) =
        ZukuAccess.Action(id, "Do $id", "command $id", state = state, module = module)

    private fun ZukuTalk.said() = items.map { item ->
        when (item) {
            is ZukuItem.User -> "user:${item.text}"
            is ZukuItem.Ai -> "ai:${item.text}"
            is ZukuItem.Thought -> "thought:${item.text}"
            is ZukuItem.Did -> "did:${item.action.id}:${item.action.state}"
            is ZukuItem.Problem -> "problem:${item.text}"
            is ZukuItem.End -> if (item.stopped) "stopped" else "end"
        }
    }

    // ---- what happens in a conversation

    @Test
    fun `an answer is put together from its pieces`() {
        val done = talk().asks("Make a tile", 1000, "Cooking")
            .thinks("", 1000).thinks("The person ", 1100).thinks("wants a tile.", 1200)
            .paragraph(3000).says("\n\nI will ", 3000).says("look.", 3100)
            .does(listOf(action(7)), 3200).follows(mapOf(7L to action(7, ZukuAccess.State.OK)))
            .says("Done.", 5000).counts(120).ends(null, 6000, "Cooked")
        assertEquals(listOf("user:Make a tile", "thought:The person wants a tile.", "ai:I will look.", "did:7:OK", "ai:Done.", "end"), done.said())
        assertEquals(2000L, (done.items[1] as ZukuItem.Thought).ms)
        assertEquals(ZukuItem.End(6, 5000, 120, "Cooked"), done.items.last())
        assertEquals("Make a tile", done.thread.title)
        assertEquals(6000L, done.thread.updated)
        assertFalse(done.working)
        assertEquals(done.items.size, done.items.map { it.id }.toSet().size)
    }

    @Test
    fun `an AI that keeps its thoughts to itself leaves none`() {
        val talk = talk().asks("Hi", 0, "").thinks("", 1)
        assertEquals(listOf("user:Hi", "thought:"), talk.said())
        assertEquals(listOf("user:Hi", "ai:Hello"), talk.says("Hello", 2).said())
        assertEquals(listOf("user:Hi", "end"), talk.ends(null, 3, "").said())
    }

    @Test
    fun `nothing is heard after it is over`() {
        val done = talk().asks("Hi", 0, "").says("Hello", 1).ends(null, 2, "")
        assertEquals(done, done.says(" there", 3))
        assertEquals(done, done.thinks("more", 3))
        assertEquals(done, done.ends("late", 3, ""))
    }

    @Test
    fun `stopping is no problem, and what was running is stopped`() {
        val working = talk().asks("Go", 0, "").does(listOf(action(1)), 1)
        val stopped = working.copy(work = working.work!!.copy(stopping = true)).ends("error_during_execution", 2, "")
        assertEquals(listOf("user:Go", "did:1:STOPPED", "stopped"), stopped.said())
        assertEquals(listOf("user:Go", "did:1:STOPPED", "problem:no network"), working.ends("no network", 2, "").said())
    }

    @Test
    fun `a module it wrote belongs to the conversation`() {
        val talk = talk().asks("Go", 0, "").does(listOf(action(1), action(2)), 1).follows(
            mapOf(1L to action(1, ZukuAccess.State.OK, "clean"), 2L to action(2, ZukuAccess.State.OK, "night"))
        )
        assertEquals(listOf("clean", "night"), talk.thread.wrote)
        assertTrue(talk.thread.isAbout("night"))
        assertFalse(talk.thread.isAbout("other"))
        // Kept through the end, which is when it is saved.
        assertEquals(listOf("clean", "night"), talk.ends(null, 2, "").thread.wrote)
    }

    @Test
    fun `an AI that forgot is told what was said, and not the question it is about to get`() {
        assertEquals("", talk().asks("First", 0, "").recap())
        val again = talk().asks("First", 0, "").says("Answer", 1).ends(null, 2, "").asks("Second", 3, "")
        assertTrue("Person: First" in again.recap())
        assertTrue("You: Answer" in again.recap())
        assertFalse("Second" in again.recap())
        // A question that was never answered is nothing to remember.
        assertEquals("", talk().asks("First", 0, "").ends("no network", 1, "").asks("Second", 2, "").recap())
    }

    @Test
    fun `titles are cut between words`() {
        assertEquals("Short", ZukuTalk.title("\n  Short \nmore"))
        val title = ZukuTalk.title("Make me a widget that lets Spotify start by itself and use the microphone")
        assertEquals("Make me a widget that lets Spotify start by itself…", title)
        assertEquals(53, ZukuTalk.title("x".repeat(80)).length)
    }

    // ---- what is kept

    @Test
    fun `a conversation is the same after it was kept`() {
        val files = ZukuThreadFiles(File(folder.root, "chats"))
        assertEquals(emptyList<ZukuThread>(), files.list())
        val talk = talk().asks("Zwei\nZeilen \u201Cquoted\u201D \uD83D\uDE00", 5, "").thinks("hm", 6).says("One\n\nTwo", 7)
            .does(listOf(action(1, ZukuAccess.State.OK, "mod")), 8).ends("why", 9, "")
        files.save(talk.thread, talk.items)
        assertEquals(listOf(talk.thread), files.list())
        assertEquals(talk.items, files.items("a"))

        files.save(talk.thread.copy(title = "Renamed", pinned = true))
        assertEquals("Renamed", files.list().single().title)
        assertEquals(talk.items, files.items("a"))

        files.delete("a")
        assertEquals(emptyList<ZukuThread>(), files.list())
        // One that is gone is not made again by a change to its name.
        files.save(talk.thread)
        assertEquals(emptyList<ZukuThread>(), files.list())
    }

    @Test
    fun `a file that is broken takes nothing else with it`() {
        val dir = folder.newFolder()
        val files = ZukuThreadFiles(dir)
        files.save(talk().thread.copy(id = "good"), listOf(ZukuItem.User(1, "x")))
        File(dir, "bad.chat").writeText("{not json\n[]\n")
        File(dir, "half.chat").writeText("")
        File(dir, "cut.chat").writeText("{\"id\":\"cut\",\"ai\":\"codex\"}\n[{\"kind\":\"us")
        assertEquals(setOf("good", "cut"), files.list().map { it.id }.toSet())
        assertNull(files.items("cut"))
        assertNull(files.items("missing"))
        assertTrue(runCatching { files.items("../../settings") }.isFailure)
    }

    @Test
    fun `what was running when the phone went off is not running any more`() {
        val left = ZukuTalk.left(talk().thread, listOf(ZukuItem.Did(1, action(1)), ZukuItem.Thought(2, "so", began = 500)))
        assertEquals(listOf("did:1:STOPPED", "thought:so"), left.said())
        assertEquals(1L, (left.items[1] as ZukuItem.Thought).ms)
        assertFalse(left.working)
    }

    @Test
    fun `search finds titles and what was said, with where`() {
        val files = ZukuThreadFiles(folder.newFolder())
        files.save(ZukuThread("a", "claude", "Battery tile", updated = 1), listOf(ZukuItem.User(1, "make it")))
        files.save(ZukuThread("b", "codex", "Other", updated = 2), listOf(ZukuItem.Ai(1, "Your battery is\nfine now")))
        files.save(ZukuThread("c", "codex", "Nothing", updated = 3), listOf(ZukuItem.Ai(1, "at all")))
        assertEquals(listOf("b" to "Your battery is fine now", "a" to null), files.search("BATTERY").map { it.first.id to it.second })
        files.save(ZukuThread("d", "codex", "Long", updated = 4), listOf(ZukuItem.Ai(1, "I tested it three times, and memory went up.")))
        assertEquals("it three times, and memory went up.", files.search("memory").single().second)
    }

    // ---- how it is shown

    private fun rows(items: List<ZukuItem>, working: Boolean = false) = chatEntries(items, working).map { entry ->
        when (entry) {
            is ChatEntry.One -> "one:${entry.item.id}"
            is ChatEntry.Folded -> "folded:${entry.did.joinToString(",") { it.id.toString() }}"
            is ChatEntry.Module -> "module:${entry.module}"
        }
    }

    private fun did(id: Long, state: ZukuAccess.State = ZukuAccess.State.OK, module: String? = null) = ZukuItem.Did(id, action(id, state, module))

    @Test
    fun `many small commands are one line, and the last ones stay in sight while it works`() {
        val items = listOf(ZukuItem.User(1, "go")) + (2L..7L).map { did(it) }
        assertEquals(listOf("one:1", "folded:2,3,4,5,6,7"), rows(items))
        assertEquals(listOf("one:1", "folded:2,3,4", "one:5", "one:6", "one:7"), rows(items, working = true))
        assertEquals(listOf("one:1", "one:2"), rows(items.take(2)))
        // Something it was not allowed to do is not hidden among what it did.
        assertEquals(listOf("folded:1,2", "one:3", "one:4"), rows(listOf(did(1), did(2), did(3, ZukuAccess.State.REFUSED), did(4))))
    }

    @Test
    fun `a module is shown once, where it was written last`() {
        val items = listOf(did(1, module = "a"), did(2), did(3, module = "a"), did(4, module = "b"))
        assertEquals(listOf("folded:1,2", "module:a", "module:b"), rows(items))
    }

    @Test
    fun `an answer is cut where its parts are`() {
        assertEquals(listOf("One\n", "Two\nstill two\n"), parts("One\n\nTwo\nstill two"))
        assertEquals(1, parts("```\na\n\nb\n```").size)
        assertEquals(1, parts("- a\n\n- b\n\n  more of b").size)
        assertEquals(listOf("- a\n", "After\n"), parts("- a\n\nAfter"))
        assertEquals(emptyList<String>(), parts("\n\n"))
    }

    @Test
    fun `it can be taken somewhere else as text`() {
        val text = written(ZukuThread("a", "claude", "T"), listOf(ZukuItem.User(1, "a\nb"), did(2), ZukuItem.Ai(3, "c")))
        assertEquals("# T\n\n> a\n> b\n\n- Do 2\n\nc\n\n", text)
    }
}
