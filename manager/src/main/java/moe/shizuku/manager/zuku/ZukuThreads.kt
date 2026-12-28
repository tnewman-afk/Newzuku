package moe.shizuku.manager.zuku

import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.utils.Diag

/** A conversation with an AI, as the list of them shows it. */
@Serializable
data class ZukuThread(
    val id: String = UUID.randomUUID().toString(),
    @SerialName("ai") val aiId: String,
    val title: String = "",
    /** The module it was started about, or null for a new one. */
    val module: String? = null,
    /** The modules the AI wrote in it. */
    val wrote: List<String> = emptyList(),
    /** What the AI's own program calls this conversation, which takes it up again. */
    val conversation: String? = null,
    val updated: Long = 0,
    val pinned: Boolean = false,
    /** Something was said in it that nobody has seen yet. */
    val unread: Boolean = false
) {
    val ai: ZukuAi get() = ZukuAi.entries.firstOrNull { it.id == aiId } ?: ZukuAi.CLAUDE

    fun isAbout(id: String): Boolean = module == id || id in wrote
}

/** One thing in a conversation, in the order it happened. */
@Serializable
sealed interface ZukuItem {
    /** Its place in the conversation. It never changes, so a list on screen can keep hold of it. */
    val id: Long

    @Serializable
    @SerialName("user")
    data class User(override val id: Long, val text: String) : ZukuItem

    @Serializable
    @SerialName("ai")
    data class Ai(override val id: Long, val text: String) : ZukuItem

    /** What it thought before it spoke. [ms] is 0 for as long as it goes on. */
    @Serializable
    @SerialName("thought")
    data class Thought(override val id: Long, val text: String, val began: Long, val ms: Long = 0) : ZukuItem

    /** Something it did to the phone. */
    @Serializable
    @SerialName("did")
    data class Did(override val id: Long, val action: ZukuAccess.Action) : ZukuItem

    @Serializable
    @SerialName("problem")
    data class Problem(override val id: Long, val text: String) : ZukuItem

    /** The end of an answer: how long it took, and whether it was cut short by the person. */
    @Serializable
    @SerialName("end")
    data class End(override val id: Long, val ms: Long, val tokens: Long = 0, val word: String = "", val stopped: Boolean = false) : ZukuItem
}

/**
 * The conversations in a folder, one file each.
 *
 * The first line is what the list shows and the second is what was said, so that the list opens
 * without reading everything anybody ever said, and so that there is no index that could be wrong.
 */
class ZukuThreadFiles(private val dir: File, private val complain: (String, Throwable) -> Unit = { _, _ -> }) {

    private val json = Json { ignoreUnknownKeys = true; classDiscriminator = "kind" }

    private fun file(id: String): File {
        require(ID.matches(id)) { "not the id of a conversation" }
        return File(dir, "$id$END")
    }

    private fun head(file: File): ZukuThread? = attempt(file) {
        file.bufferedReader().use { it.readLine() }?.let<String, ZukuThread>(json::decodeFromString)
    }

    private fun <T> attempt(file: File, read: () -> T?): T? =
        runCatching(read).onFailure { complain("could not read ${file.name}", it) }.getOrNull()

    private fun files(): List<File> = dir.listFiles { file -> file.name.endsWith(END) }.orEmpty().toList()

    fun list(): List<ZukuThread> = files().mapNotNull(::head)

    /** What was said, or null when that cannot be read. */
    fun items(id: String): List<ZukuItem>? {
        val file = file(id)
        return attempt(file) {
            file.bufferedReader().use { it.readLine(); it.readLine() }?.let<String, List<ZukuItem>>(json::decodeFromString)
        }
    }

    fun save(thread: ZukuThread, items: List<ZukuItem>) = write(thread, json.encodeToString(items))

    /** Changes only what the list shows. */
    fun save(thread: ZukuThread) {
        val file = file(thread.id)
        if (!file.isFile) return
        val said = attempt(file) { file.bufferedReader().use { it.readLine(); it.readLine() } } ?: return
        write(thread, said)
    }

    /** Whole or not at all: a phone can be switched off in the middle of anything. */
    private fun write(thread: ZukuThread, said: String) {
        dir.mkdirs()
        val file = file(thread.id)
        val next = File(dir, "${file.name}.tmp")
        next.outputStream().use { output ->
            output.write("${json.encodeToString(thread)}\n$said\n".toByteArray())
            output.fd.sync()
        }
        if (!next.renameTo(file)) {
            file.writeBytes(next.readBytes())
            next.delete()
        }
    }

    fun delete(id: String) {
        file(id).delete()
    }

    /** The conversations with [words] in them. Beside each, where, when it is not in the title. */
    fun search(words: String): List<Pair<ZukuThread, String?>> = list().sortedByDescending { it.updated }.mapNotNull { thread ->
        if (thread.title.contains(words, ignoreCase = true)) return@mapNotNull thread to null
        items(thread.id).orEmpty().firstNotNullOfOrNull { item ->
            val text = when (item) {
                is ZukuItem.User -> item.text
                is ZukuItem.Ai -> item.text
                else -> return@firstNotNullOfOrNull null
            }
            val at = text.indexOf(words, ignoreCase = true)
            if (at < 0) return@firstNotNullOfOrNull null
            // From a few words before, and from the beginning of one.
            val from = if (at <= BEFORE) 0 else text.indexOfAny(charArrayOf(' ', '\n'), at - BEFORE).takeIf { it in 0 until at }?.plus(1) ?: at
            text.substring(from, (at + words.length + AFTER).coerceAtMost(text.length)).replace('\n', ' ').trim()
        }?.let { thread to it }
    }

    private companion object {
        const val BEFORE = 24
        const val AFTER = 60
        const val END = ".chat"
        val ID = Regex("[0-9A-Za-z-]{1,64}")
    }
}

/** The conversations on this phone. They stay on it: nothing here is in Android's backup. */
@OptIn(ExperimentalCoroutinesApi::class)
object ZukuThreads {

    private const val TAG = "ZukuThreads"

    private val files by lazy {
        ZukuThreadFiles(File(ShizukuApplication.appContext.filesDir, "zuku-chats")) { what, why -> Diag.warn(TAG, what, why) }
    }

    /** One thing at a time, in the order it was asked for. */
    private val disk = Dispatchers.IO.limitedParallelism(1)
    private val known = MutableStateFlow<List<ZukuThread>?>(null)

    /** The newest first, or null until they have been read. */
    val list = known.asStateFlow()

    init {
        Zuku.scope.launch(disk) { known.value = sorted(files.list()) }
    }

    private fun sorted(threads: List<ZukuThread>) = threads.sortedByDescending { it.updated }

    private fun show(thread: ZukuThread) = known.update { list ->
        sorted(list.orEmpty().filter { it.id != thread.id } + thread)
    }

    private fun write(what: String, work: () -> Unit) {
        Zuku.scope.launch(disk) { runCatching(work).onFailure { Diag.warn(TAG, "could not $what", it) } }
    }

    fun save(thread: ZukuThread, items: List<ZukuItem>) = write("save a conversation") {
        show(thread)
        files.save(thread, items)
    }

    /** For a conversation that is not open: only what the list shows of it changes. */
    fun change(id: String, change: (ZukuThread) -> ZukuThread) = write("change a conversation") {
        val old = known.value?.firstOrNull { it.id == id } ?: return@write
        val new = change(old)
        show(new)
        files.save(new)
    }

    fun delete(ids: Collection<String>) = write("delete a conversation") {
        known.update { list -> list?.filter { it.id !in ids } }
        ids.forEach(files::delete)
    }

    suspend fun items(id: String): List<ZukuItem>? = withContext(disk) { files.items(id) }

    suspend fun search(words: String): List<Pair<ZukuThread, String?>> = withContext(disk) { files.search(words) }

    suspend fun find(id: String?): ZukuThread? = withContext(disk) { known.value?.firstOrNull { it.id == id } }

    /** The one spoken in last that is about [module]. */
    suspend fun about(module: String): ZukuThread? = withContext(disk) { known.value?.firstOrNull { it.isAbout(module) } }
}
