package moe.shizuku.manager.zuku

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.utils.newShellProcess

internal fun JsonObject.child(key: String): JsonObject = this[key] as? JsonObject ?: JsonObject(emptyMap())
internal fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content
internal fun JsonObject.string(key: String): String = text(key) ?: throw IOException("The answer had no $key.")
internal fun JsonObject.long(key: String): Long = text(key)?.toLongOrNull() ?: 0L

/** A running AI program: lines in and lines out. */
internal class ZukuCli private constructor(val process: Process, private val errors: String?) {

    private val input = process.outputStream

    suspend fun send(line: String) = withContext(Dispatchers.IO) {
        synchronized(input) {
            input.write((line + "\n").toByteArray())
            input.flush()
        }
    }

    /** Hands over every line until the program ends. */
    suspend fun read(take: suspend (JsonObject) -> Unit) = withContext(Dispatchers.IO) {
        val reader = process.inputStream.bufferedReader()
        while (true) {
            val line = try {
                reader.readLine()
            } catch (e: IOException) {
                null
            } ?: break
            val message = runCatching { Json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: continue
            take(message)
        }
    }

    /** The last thing it complained about, for when it ended by itself. */
    suspend fun trouble(): String {
        val said = errors?.let { Zuku.shell("tail -n 5 $it", 5)?.output }.orEmpty().trim()
        return said.ifEmpty { "The program ended." }.take(600)
    }

    fun close() {
        runCatching { input.close() }
        runCatching { process.destroy() }
    }

    companion object {

        /** What every program is started with. The tokens are in a file only shell can read. */
        fun environment(ai: ZukuAi): String = ". ${ai.dir}.env; cd ${ZukuAi.HOME}"

        suspend fun prepare(ai: ZukuAi) {
            val base = ZukuAi.BASE
            Zuku.shell(
                "umask 077; mkdir -p ${ZukuAi.HOME} $base/tmp; chmod 700 $base; " +
                    // One file with the certificates Android trusts. The newer place is asked first.
                    "[ -s $base/ca.pem ] || for d in /apex/com.android.conscrypt/cacerts /system/etc/security/cacerts; do " +
                    "[ -d \$d ] && cat \$d/* > $base/ca.pem && break; done",
                20
            )
            write("${ai.dir}.env", buildString {
                appendLine("export HOME=${ZukuAi.HOME} TMPDIR=$base/tmp PATH=${ai.dir}:/system/bin LANG=C.UTF-8 TERM=dumb SHELL=/system/bin/sh")
                appendLine("export SSL_CERT_FILE=$base/ca.pem NO_PROXY=127.0.0.1,localhost no_proxy=127.0.0.1,localhost")
                // The one built for Android looks names up by itself; the two for Linux cannot.
                if (ai != ZukuAi.ANTIGRAVITY) {
                    val proxy = "http://newzuku:${ZukuLink.ownToken}@127.0.0.1:${ZukuLink.port.takeIf { it > 0 } ?: ZukuLink.PORT}"
                    appendLine("export HTTPS_PROXY=$proxy https_proxy=$proxy")
                }
                if (ai == ZukuAi.CLAUDE) {
                    appendLine("export DISABLE_AUTOUPDATER=1 CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC=1 MCP_TOOL_TIMEOUT=660000 USE_BUILTIN_RIPGREP=0")
                }
                if (ai == ZukuAi.ANTIGRAVITY) appendLine("export AGY_CLI_DISABLE_AUTO_UPDATE=1")
            })
        }

        /** Through stdin, so that what is in it is on no command line. */
        suspend fun write(path: String, text: String) = write(path, text.toByteArray())

        suspend fun write(path: String, bytes: ByteArray) = withContext(Dispatchers.IO) {
            val process = newShellProcess("umask 077; mkdir -p \"\$(dirname $path)\"; cat > $path") ?: throw IOException(ZukuRunner.NO_SHIZUKU)
            process.outputStream.use { it.write(bytes) }
            process.waitFor()
            process.destroy()
        }

        suspend fun start(ai: ZukuAi, words: String, together: Boolean = false): ZukuCli = withContext(Dispatchers.IO) {
            prepare(ai)
            val errors = "${ZukuAi.BASE}/tmp/${ai.id}.err"
            val process = newShellProcess("${environment(ai)}\nexec ${ai.program} $words 2>${if (together) "&1" else errors}")
                ?: throw IOException(ZukuRunner.NO_SHIZUKU)
            ZukuCli(process, errors.takeUnless { together })
        }
    }
}

/**
 * What a program does with tools of its own. They do not come through [ZukuTools], so they are
 * put where the person looks from here.
 */
internal class ZukuOwnWork {
    private class Work(val action: Long, val detail: String)

    private val running = ConcurrentHashMap<String, Work>()

    fun began(id: String, title: String, detail: String) {
        running[id] = Work(ZukuAccess.began(title, detail), detail)
    }

    fun detail(id: String?): String = id?.let { running[it] }?.detail.orEmpty()

    fun ended(id: String, state: ZukuAccess.State, output: String) {
        running.remove(id)?.let { ZukuAccess.finish(it.action, state, output) }
    }

    /** Nothing more will be heard about what is still open. */
    fun over() = running.keys.toList().forEach { ended(it, ZukuAccess.State.STOPPED, "") }
}

/** What a session tells the chat. */
internal interface ZukuAiEvents {
    fun text(more: String)
    /** It is thinking. [more] is empty when it only began to, and stays empty when it keeps that to itself. */
    fun thought(more: String)
    /** It wrote [more] tokens. */
    fun tokens(more: Long)
    /** What comes next is a new paragraph and not more of the last one. */
    fun paragraph()
    /** [lost] is whether the problem is that it does not know the conversation it was to go on with. */
    fun finished(problem: String?, lost: Boolean = false)
    fun ended(why: String)
}

internal interface ZukuAiSession {
    suspend fun send(text: String, choice: ZukuChoice)

    /** False when the only way to stop it is to end it. */
    suspend fun interrupt(): Boolean

    /** What another session needs to take this conversation up again, once it is known. */
    val conversation: String?

    /** Whether [choice] can be used without starting again. */
    fun canUse(choice: ZukuChoice): Boolean = true
    fun close()

    companion object {
        suspend fun start(ai: ZukuAi, events: ZukuAiEvents, prompt: String, choice: ZukuChoice, resume: String?): ZukuAiSession =
            when (ai) {
                ZukuAi.CLAUDE -> ClaudeSession.start(events, prompt, choice, resume)
                ZukuAi.CODEX -> CodexSession.start(events, prompt, resume)
                ZukuAi.ANTIGRAVITY -> AntigravitySession.start(events, prompt, choice, resume)
            }

        /** Deletes what the programs themselves keep of [conversations]. */
        suspend fun forget(conversations: Collection<String>) {
            val ids = conversations.filter(CONVERSATION::matches).ifEmpty { return }
            val names = ids.joinToString(" -o ") { "-name '*$it*'" }
            Zuku.shell("find ${ZukuAi.HOME} -depth \\( $names \\) -exec rm -rf {} +", 60)
        }

        /** Long enough that it can be the name of nothing else. */
        private val CONVERSATION = Regex("[0-9A-Za-z-]{16,64}")
    }
}

internal class ClaudeControl(private val cli: ZukuCli) {
    private val waiting = ConcurrentHashMap<String, CompletableDeferred<JsonObject>>()
    private val ids = AtomicInteger()

    suspend fun ask(what: String, more: JsonObjectBuilder.() -> Unit = {}): JsonObject {
        val id = "newzuku-${ids.incrementAndGet()}"
        val answer = CompletableDeferred<JsonObject>()
        waiting[id] = answer
        cli.send(buildJsonObject {
            put("type", "control_request")
            put("request_id", id)
            putJsonObject("request") { put("subtype", what); more() }
        }.toString())
        return answer.await()
    }

    /** Whether [message] was an answer to a question from here. */
    fun took(message: JsonObject): Boolean {
        if (message.text("type") != "control_response") return false
        val response = message.child("response")
        val answer = waiting.remove(response.text("request_id").orEmpty()) ?: return true
        if (response.text("subtype") == "success") answer.complete(response.child("response"))
        else answer.completeExceptionally(IOException(response.text("error") ?: "It did not work."))
        return true
    }

    fun closed(why: String) = waiting.values.forEach { it.completeExceptionally(IOException(why)) }
}

internal class ClaudeSession private constructor(
    private val cli: ZukuCli,
    private val events: ZukuAiEvents,
    private var used: ZukuChoice
) : ZukuAiSession {

    private val control = ClaudeControl(cli)
    private val work = ZukuOwnWork()

    override var conversation: String? = null
        private set

    override suspend fun send(text: String, choice: ZukuChoice) {
        if (choice.model != used.model) control.ask("set_model") { put("model", choice.model.ifEmpty { "default" }) }
        if (choice.effort != used.effort) control.ask("apply_flag_settings") {
            putJsonObject("settings") { put("effortLevel", choice.effort.ifEmpty { null }) }
        }
        used = choice
        cli.send(buildJsonObject {
            put("type", "user")
            putJsonObject("message") {
                put("role", "user")
                putJsonArray("content") { add(buildJsonObject { put("type", "text"); put("text", text) }) }
            }
        }.toString())
    }

    override suspend fun interrupt(): Boolean = runCatching { withTimeout(5000) { control.ask("interrupt") } }.isSuccess
    override fun close() = cli.close()

    private suspend fun took(message: JsonObject) {
        if (control.took(message)) return
        message.text("session_id")?.let { conversation = it }
        when (message.text("type")) {
            "stream_event" -> {
                val event = message.child("event")
                when (event.text("type")) {
                    "content_block_start" ->
                        if (event.child("content_block").text("type") == "thinking") events.thought("") else events.paragraph()
                    "content_block_delta" -> event.child("delta").let { delta ->
                        delta.text("text")?.let(events::text)
                        delta.text("thinking")?.let(events::thought)
                    }
                    "content_block_stop" -> events.paragraph()
                    "message_delta" -> events.tokens(event.child("usage").long("output_tokens"))
                }
            }
            // It asks before it uses a tool that changes something. The setting answers, or the person.
            "control_request" -> {
                val request = message.child("request")
                if (request.text("subtype") != "can_use_tool") return
                // In its own time: a person may be asked, and it goes on talking meanwhile.
                Zuku.scope.launch {
                    val input = request.child("input")
                    val name = request.text("tool_name").orEmpty()
                    val command = input.text("command")
                    val allowed = when {
                        name.startsWith(OURS) -> true
                        command != null -> ZukuAccess.allows(command)
                        else -> ZukuAccess.allowsFile("$name ${about(input)}")
                    }
                    cli.send(buildJsonObject {
                        put("type", "control_response")
                        putJsonObject("response") {
                            put("subtype", "success")
                            put("request_id", message.text("request_id"))
                            putJsonObject("response") {
                                put("behavior", if (allowed) "allow" else "deny")
                                if (allowed) put("updatedInput", input) else put("message", "The person said no, or did not answer.")
                            }
                        }
                    }.toString())
                }
            }
            "assistant" -> content(message).filter { it.text("type") == "tool_use" }.forEach { use ->
                val name = use.text("name").orEmpty()
                if (!name.startsWith(OURS)) work.began(use.text("id").orEmpty(), TITLES[name] ?: name, about(use.child("input")))
            }
            "user" -> content(message).filter { it.text("type") == "tool_result" }.forEach { result ->
                val said = result.text("content") ?: (result["content"] as? JsonArray).orEmpty()
                    .mapNotNull { (it as? JsonObject)?.text("text") }.joinToString("\n")
                val state = if (result.text("is_error") == "true") ZukuAccess.State.FAILED else ZukuAccess.State.OK
                work.ended(result.text("tool_use_id").orEmpty(), state, said)
            }
            "result" -> {
                work.over()
                val errors = (message["errors"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
                events.finished(
                    (message.text("result")?.ifBlank { null } ?: errors.firstOrNull() ?: message.text("subtype")).takeIf { message.text("is_error") == "true" },
                    lost = errors.any { it.startsWith(LOST) }
                )
            }
        }
    }

    private fun content(message: JsonObject): List<JsonObject> =
        (message.child("message")["content"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

    /** What a tool is used on, which each of them has another word for. */
    private fun about(input: JsonObject): String =
        listOf("command", "file_path", "path", "url", "query", "pattern").firstNotNullOfOrNull(input::text).orEmpty()

    companion object {
        private const val OURS = "mcp__newzuku__"
        private const val LOST = "No conversation found"

        /**
         * Its own tools beside the ones from here. Its shell is not among them, because it only knows
         * bash and Android has none: `run_command` and `run_linux` are its shells.
         */
        private const val TOOLS = "Read,Write,Edit,WebFetch,WebSearch"
        private val TITLES = mapOf(
            "Read" to "Read a file", "Write" to "Write a file", "Edit" to "Change a file",
            "WebFetch" to "Read a web page", "WebSearch" to "Search the web"
        )

        const val TALK = "--output-format stream-json --verbose --input-format stream-json"

        suspend fun start(events: ZukuAiEvents, prompt: String, choice: ZukuChoice, resume: String?): ClaudeSession {
            val files = ZukuAi.CLAUDE.dir
            ZukuCli.write("$files.mcp.json", buildJsonObject {
                putJsonObject("mcpServers") {
                    putJsonObject("newzuku") {
                        put("type", "http")
                        put("url", ZukuLink.url)
                        putJsonObject("headers") { put("Authorization", "Bearer ${ZukuLink.ownToken}") }
                    }
                }
            }.toString())
            ZukuCli.write("$files.prompt.md", prompt)
            val cli = ZukuCli.start(
                ZukuAi.CLAUDE,
                "$TALK --include-partial-messages --permission-prompt-tool stdio --mcp-config $files.mcp.json --strict-mcp-config " +
                    "--tools $TOOLS --allowedTools mcp__newzuku,WebFetch,WebSearch --append-system-prompt-file $files.prompt.md" +
                    (if (choice.model.isEmpty()) "" else " --model ${ZukuCatalog.quote(choice.model)}") +
                    (if (choice.effort.isEmpty()) "" else " --effort ${ZukuCatalog.quote(choice.effort)}") +
                    (resume?.let { " --resume ${ZukuCatalog.quote(it)}" } ?: "")
            )
            val session = ClaudeSession(cli, events, choice)
            session.conversation = resume
            Zuku.scope.launch {
                cli.read(session::took)
                val why = cli.trouble()
                session.control.closed(why)
                session.work.over()
                events.ended(why)
            }
            return session
        }
    }
}

internal class CodexRpc(private val cli: ZukuCli, private val told: suspend (String, JsonObject) -> Unit) {
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<JsonObject>>()
    private val ids = AtomicInteger()
    val work = ZukuOwnWork()

    suspend fun ask(method: String, params: JsonObjectBuilder.() -> Unit): JsonObject {
        val id = ids.incrementAndGet()
        val answer = CompletableDeferred<JsonObject>()
        waiting[id] = answer
        cli.send(buildJsonObject { put("id", id); put("method", method); putJsonObject("params", params) }.toString())
        return answer.await()
    }

    suspend fun hello() {
        ask("initialize") {
            putJsonObject("clientInfo") {
                put("name", "newzuku"); put("title", "Newzuku"); put("version", BuildConfig.VERSION_NAME)
            }
        }
        cli.send(buildJsonObject { put("method", "initialized") }.toString())
    }

    suspend fun took(message: JsonObject) {
        val method = message.text("method")
        val id = message["id"]
        when {
            method != null && id != null -> answer(id, method, message.child("params"))
            method != null -> told(method, message.child("params"))
            else -> {
                val answer = waiting.remove(message.text("id")?.toIntOrNull() ?: 0) ?: return
                val error = message["error"] as? JsonObject
                if (error != null) answer.completeExceptionally(IOException(error.text("message") ?: "It did not work."))
                else answer.complete(message.child("result"))
            }
        }
    }

    /** It asks before a command or a file change of its own. The setting answers, or the person. */
    private suspend fun answer(id: JsonElement, method: String, params: JsonObject) {
        when (method) {
            "mcpServer/elicitation/request" -> reply(id) {
                putJsonObject("result") {
                    put("action", if (params.text("serverName") == "newzuku") "accept" else "decline")
                    put("content", JsonNull)
                }
            }
            // In its own time: a person may be asked, and it goes on talking meanwhile.
            "item/commandExecution/requestApproval", "item/fileChange/requestApproval" -> Zuku.scope.launch {
                val about = params.text("command") ?: work.detail(params.text("itemId")).ifEmpty { params.text("reason").orEmpty() }
                val allowed = if (method.startsWith("item/command")) ZukuAccess.allows(about) else ZukuAccess.allowsFile(about)
                reply(id) { putJsonObject("result") { put("decision", if (allowed) "accept" else "decline") } }
            }
            else -> reply(id) { putJsonObject("error") { put("code", -32601); put("message", "Not supported here.") } }
        }
    }

    private suspend fun reply(id: JsonElement, answer: JsonObjectBuilder.() -> Unit) =
        cli.send(buildJsonObject { put("id", id); answer() }.toString())

    /** Shows a command or a file change of its own, from when it begins to how it ended. */
    fun show(method: String, item: JsonObject) {
        val id = item.text("id") ?: return
        if (method == "item/started") when (item.text("type")) {
            "commandExecution" -> work.began(id, "Run a command", item.text("command").orEmpty())
            "fileChange" -> work.began(id, "Change files", (item["changes"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.text("path") }.joinToString("\n"))
        } else work.ended(
            id,
            when (item.text("status")) {
                "completed" -> if (item.text("exitCode").let { it == null || it == "0" }) ZukuAccess.State.OK else ZukuAccess.State.FAILED
                "declined" -> ZukuAccess.State.REFUSED
                else -> ZukuAccess.State.FAILED
            },
            item.text("aggregatedOutput").orEmpty()
        )
    }

    fun closed(why: String) = waiting.values.forEach { it.completeExceptionally(IOException(why)) }
}

internal class CodexSession private constructor(private val cli: ZukuCli, private val events: ZukuAiEvents) : ZukuAiSession {

    private val rpc = CodexRpc(cli, ::told)
    private var thread = ""
    private var turn = ""

    override val conversation: String? get() = thread.ifEmpty { null }

    override suspend fun send(text: String, choice: ZukuChoice) {
        turn = rpc.ask("turn/start") {
            put("threadId", thread)
            putJsonArray("input") { add(buildJsonObject { put("type", "text"); put("text", text) }) }
            if (choice.model.isNotEmpty()) put("model", choice.model)
            if (choice.effort.isNotEmpty()) put("effort", choice.effort)
            put("summary", "auto")
        }.child("turn").text("id").orEmpty()
    }

    override suspend fun interrupt(): Boolean = runCatching {
        withTimeout(5000) { rpc.ask("turn/interrupt") { put("threadId", thread); put("turnId", turn) } }
    }.isSuccess

    override fun close() = cli.close()

    private fun told(method: String, params: JsonObject) {
        when (method) {
            "item/started", "item/completed" -> {
                val item = params.child("item")
                val began = method == "item/started"
                when (item.text("type")) {
                    "agentMessage" -> if (began) events.paragraph()
                    "reasoning" -> if (began) events.thought("") else events.paragraph()
                    else -> rpc.show(method, item)
                }
            }
            "item/agentMessage/delta" -> params.text("delta")?.let(events::text)
            "item/reasoning/summaryTextDelta" -> params.text("delta")?.let(events::thought)
            "item/reasoning/summaryPartAdded" -> if (params.long("summaryIndex") > 0) events.thought("\n\n")
            "thread/tokenUsage/updated" -> events.tokens(params.child("tokenUsage").child("last").long("outputTokens"))
            "turn/completed" -> {
                rpc.work.over()
                val done = params.child("turn")
                events.finished(
                    done.child("error").text("message") ?: "It did not finish.".takeIf { done.text("status") == "failed" }
                )
            }
        }
    }

    companion object {
        const val TALK = "app-server --listen stdio://"

        suspend fun start(events: ZukuAiEvents, prompt: String, resume: String?): CodexSession {
            val cli = ZukuCli.start(ZukuAi.CODEX, TALK)
            val session = CodexSession(cli, events)
            Zuku.scope.launch {
                cli.read(session.rpc::took)
                val why = cli.trouble()
                session.rpc.closed(why)
                session.rpc.work.over()
                events.ended(why)
            }
            try {
                withTimeout(60_000) {
                    session.rpc.hello()
                    session.thread = session.rpc.ask(if (resume == null) "thread/start" else "thread/resume") {
                        if (resume != null) put("threadId", resume)
                        put("cwd", ZukuAi.HOME)
                        // It asks before anything that is not plainly harmless, and [CodexRpc.answer] answers.
                        put("approvalPolicy", "untrusted")
                        put("sandbox", "danger-full-access")
                        put("developerInstructions", prompt)
                        putJsonObject("config") {
                            put("web_search", "live")
                            put("features.shell_tool", true)
                            putJsonObject("mcp_servers") {
                                putJsonObject("newzuku") {
                                    put("url", ZukuLink.url)
                                    putJsonObject("http_headers") { put("Authorization", "Bearer ${ZukuLink.ownToken}") }
                                    put("tool_timeout_sec", 660)
                                    put("default_tools_approval_mode", "approve")
                                }
                            }
                        }
                    }.child("thread").string("id")
                }
            } catch (e: Exception) {
                // Nobody else knows of it yet, and it would stay for as long as the app does.
                cli.close()
                throw e
            }
            return session
        }
    }
}

internal class AntigravitySession private constructor(
    private val cli: ZukuCli,
    private val events: ZukuAiEvents,
    private val used: ZukuChoice,
    /** Goes in front of the first message: it has no place of its own for one. */
    private var prompt: String?
) : ZukuAiSession {

    private var step = -1
    private val full = ZukuAccess.full

    override var conversation: String? = null
        private set

    /** The model is a word on its command line and its rights are in a file, so a change of them is another start. */
    override fun canUse(choice: ZukuChoice): Boolean = choice == used && full == ZukuAccess.full

    override suspend fun send(text: String, choice: ZukuChoice) {
        val whole = listOfNotNull(prompt, text).joinToString("\n\n---\n\n")
        prompt = null
        cli.send(buildJsonObject {
            put("event", "user")
            putJsonObject("message") { put("content", whole) }
        }.toString())
    }

    /** It has no way to be interrupted, so it is ended and the next message takes it up again. */
    override suspend fun interrupt(): Boolean = false
    override fun close() = cli.close()

    private fun took(message: JsonObject) {
        message.text("conversation_id")?.let { conversation = it }
        when (message.text("event")) {
            "step_update" -> {
                val update = message.child("step_update")
                if (update.text("step_type") != "agent_response") return
                val index = update.text("step_index")?.toIntOrNull() ?: -1
                if (index != step) { step = index; events.paragraph() }
                update.text("text_delta")?.let(events::text)
            }
            "result" -> {
                val result = message.child("result")
                events.finished((result.text("error") ?: "It did not finish.").takeIf { result.text("status") != "SUCCESS" })
            }
        }
    }

    companion object {
        suspend fun start(events: ZukuAiEvents, prompt: String, choice: ZukuChoice, resume: String?): AntigravitySession {
            ZukuCli.write("${ZukuAi.HOME}/.gemini/config/mcp_config.json", buildJsonObject {
                putJsonObject("mcpServers") {
                    putJsonObject("newzuku") {
                        put("serverUrl", ZukuLink.url)
                        putJsonObject("headers") { put("Authorization", "Bearer ${ZukuLink.ownToken}") }
                        put("timeoutSeconds", 660)
                    }
                }
            }.toString())
            ZukuCli.write("${ZukuAi.HOME}/.gemini/antigravity-cli/settings.json", buildJsonObject {
                putJsonObject("permissions") {
                    // It cannot ask from here. Files of its own go by the setting, and for commands it has
                    // run_command and run_linux, where the one question there always is can be asked.
                    putJsonArray("allow") { add("mcp(newzuku/*)"); if (ZukuAccess.full) add("write_file(*)") }
                    putJsonArray("deny") { add("command(*)"); if (!ZukuAccess.full) add("write_file(*)") }
                }
            }.toString())
            val slug = ZukuModels.antigravitySlug(choice, ZukuAiSetup.of(ZukuAi.ANTIGRAVITY).models)
            val cli = ZukuCli.start(
                ZukuAi.ANTIGRAVITY,
                "--input-format stream-json --output-format stream-json" +
                    (slug?.let { " --model ${ZukuCatalog.quote(it)}" } ?: "") +
                    (resume?.let { " --conversation ${ZukuCatalog.quote(it)}" } ?: "")
            )
            val session = AntigravitySession(cli, events, choice, prompt.takeIf { resume == null })
            session.conversation = resume
            Zuku.scope.launch {
                cli.read(session::took)
                events.ended(cli.trouble())
            }
            return session
        }
    }
}
