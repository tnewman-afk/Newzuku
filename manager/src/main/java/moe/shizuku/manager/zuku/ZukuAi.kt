package moe.shizuku.manager.zuku

import android.content.Context
import android.os.Build
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.newShellProcess
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * The AI programs that can run on the phone itself: each maker's own command line program, fetched
 * from that maker and signed in to by the person with the account they already have.
 *
 * They run as shell through Shizuku, because an app may not run a program it has downloaded. What
 * they do to the phone goes through [ZukuTools], or is asked about and shown by their session, so
 * that it is on the screen and can be stopped either way.
 */
enum class ZukuAi(val id: String, val label: String, val maker: String, val source: String) {
    CLAUDE("claude", "Claude", "Anthropic", "downloads.claude.ai"),
    CODEX("codex", "Codex", "OpenAI", "github.com/openai/codex"),
    ANTIGRAVITY("antigravity", "Antigravity", "Google", "antigravity.google");

    internal val dir get() = "$BASE/$id"

    /** How the program is started. The words after it are added by whoever calls. */
    internal val program: String
        get() = when (this) {
            // Built for Linux: it needs a Linux loader, which is fetched with it.
            CLAUDE -> "\"$dir/lib/ld-musl-aarch64.so.1\" --library-path \"$dir/lib\" \"$dir/claude\""
            CODEX -> "\"$dir/codex\""
            ANTIGRAVITY -> "\"$dir/antigravity\""
        }

    companion object {
        internal const val BASE = "/data/local/tmp/newzuku-ai"
        internal const val HOME = "$BASE/home"

        /** All three publish their programs for 64-bit ARM, which is what phones are. */
        val supported: Boolean get() = "arm64-v8a" in Build.SUPPORTED_ABIS
    }
}

/**
 * A model as its maker's program lists it, and how hard it can be asked to think.
 *
 * Asked of the program each time and never written down here, because which models there are is a
 * matter of the account and of the month.
 */
data class ZukuModel(
    val id: String,
    val label: String,
    val about: String = "",
    val efforts: List<String> = emptyList(),
    val isDefault: Boolean = false,
    /** The level it thinks at when nobody chose one, or empty when it does not say. */
    val effort: String = ""
)

/** The model and the reasoning level somebody chose. Empty is the program's own default. */
data class ZukuChoice(
    val model: String = "",
    val effort: String = "",
    /** The model's name, for before the list of models has been asked for. */
    val label: String = ""
)

internal object ZukuModels {

    private val EFFORT = Regex("-(minimal|low|medium|high|xhigh|max)$")
    private val EFFORT_NAME = Regex(" *\\((Minimal|Low|Medium|High|XHigh|Max)\\)$", RegexOption.IGNORE_CASE)

    fun claude(list: JsonArray?): List<ZukuModel> = list.orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { model ->
        val id = model.text("value") ?: return@mapNotNull null
        ZukuModel(
            id = id,
            label = model.text("displayName") ?: id,
            // What it would cost by the token is of no use to somebody with a plan.
            about = model.text("description").orEmpty().substringBefore(" · $"),
            efforts = (model["supportedEffortLevels"] as? JsonArray).orEmpty().map { it.toString().trim('"') },
            isDefault = id == "default"
        )
    }

    fun codex(list: JsonArray?): List<ZukuModel> = list.orEmpty().mapNotNull { it as? JsonObject }
        .filter { it.text("hidden") != "true" }
        .mapNotNull { model ->
            val id = model.text("model") ?: model.text("id") ?: return@mapNotNull null
            ZukuModel(
                id = id,
                label = model.text("displayName") ?: id,
                about = model.text("description").orEmpty(),
                efforts = (model["supportedReasoningEfforts"] as? JsonArray).orEmpty()
                    .mapNotNull { (it as? JsonObject)?.text("reasoningEffort") },
                isDefault = model.text("isDefault") == "true",
                effort = model.text("defaultReasoningEffort").orEmpty()
            )
        }

    /**
     * Antigravity lists every level as a model of its own, `gemini-4-neon-high` beside
     * `gemini-4-neon-low`. They are put back together, so that all three are chosen the same way.
     */
    fun antigravity(output: String): List<ZukuModel> = output.lines()
        .mapNotNull { Regex("^([a-z0-9][a-z0-9.-]+)\\s{2,}(\\S.*)$").find(it.trim())?.destructured }
        .map { (slug, name) -> Triple(slug.replace(EFFORT, ""), name.trim().replace(EFFORT_NAME, ""), EFFORT.find(slug)?.groupValues?.get(1)) }
        .groupBy { it.first }
        .map { (id, levels) -> ZukuModel(id, levels.first().second, efforts = levels.mapNotNull { it.third }.asReversed()) }

    /** The name Antigravity knows [choice] by, or null for its own default. */
    fun antigravitySlug(choice: ZukuChoice, models: List<ZukuModel>): String? {
        if (choice.model.isEmpty()) return null
        val efforts = models.firstOrNull { it.id == choice.model }?.efforts.orEmpty()
        val effort = choice.effort.takeIf { it in efforts } ?: efforts.firstOrNull { it == "medium" } ?: efforts.firstOrNull()
        return if (effort == null) choice.model else "${choice.model}-$effort"
    }
}

/** One file to fetch. [hash] is the maker's own, and a file that does not match is not used. */
internal data class ZukuFile(val url: String, val name: String, val size: Long, val hash: String, val algorithm: String = "SHA-256")

data class ZukuRelease internal constructor(val version: String, internal val files: List<ZukuFile>) {
    val size: Long get() = files.sumOf { it.size }
}

sealed interface ZukuSignIn {
    data object None : ZukuSignIn
    data object Starting : ZukuSignIn
    /** Open [url] and type [code] there. */
    data class TypeThere(val url: String, val code: String) : ZukuSignIn
    /** Open [url], and bring back the code it shows. */
    data class PasteHere(val url: String) : ZukuSignIn
    data class Failed(val why: String) : ZukuSignIn
}

/** Which programs are on the phone, getting them, signing in, and choosing a model. */
object ZukuAiSetup {

    private const val TAG = "ZukuAi"
    private const val LOGIN_MS = 15 * 60_000L
    private val LOGIN_URL = Regex("https://[^\\s\"'<>]+(?=\\s)")

    data class State(
        val version: String? = null,
        val signedIn: Boolean = false,
        val checked: Boolean = false,
        /** 0 to 1 while it is being fetched. */
        val progress: Float? = null,
        val problem: String? = null,
        val signIn: ZukuSignIn = ZukuSignIn.None,
        val models: List<ZukuModel> = emptyList(),
        val loadingModels: Boolean = false,
        val choice: ZukuChoice = ZukuChoice()
    ) {
        val ready: Boolean get() = version != null && signedIn

        /** The chosen model, or the default one. */
        val model: ZukuModel?
            get() = models.firstOrNull { it.id == choice.model } ?: models.firstOrNull { it.isDefault } ?: models.firstOrNull()

        val efforts: List<String> get() = model?.efforts.orEmpty()
    }

    private val context get() = ShizukuApplication.appContext
    private val prefs get() = context.getSharedPreferences("zuku_ai", Context.MODE_PRIVATE)

    private val states = MutableStateFlow(ZukuAi.entries.associateWith { State() })
    val state = states.asStateFlow()

    private val jobs = ConcurrentHashMap<ZukuAi, Job>()

    @Volatile
    private var login: Login? = null

    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    }

    fun of(ai: ZukuAi): State = states.value.getValue(ai)

    private fun update(ai: ZukuAi, change: (State) -> State) {
        synchronized(states) { states.value = states.value + (ai to change(of(ai))) }
    }

    /** The one used last, to open the chat with. */
    var last: ZukuAi?
        get() = ZukuAi.entries.firstOrNull { it.id == prefs.getString("last", null) }
        set(value) = prefs.edit().putString("last", value?.id).apply()

    /** Looks at what is there. It takes a moment, because each program is asked itself. */
    suspend fun check(ai: ZukuAi) = withContext(Dispatchers.IO) {
        // Without Shizuku nothing can be asked, and what was known before is still the best guess.
        val asked = Zuku.shell("cat ${ai.dir}/version", 10) ?: return@withContext update(ai) { it.copy(checked = true) }
        val version = asked.takeIf { it.exitCode == 0 }?.output?.trim()
        val signedIn = version != null && signedIn(ai)
        // Which models there are belongs to the account, and so does the choice of one.
        if (!signedIn) choose(ai, ZukuChoice())
        update(ai) {
            it.copy(
                version = version, signedIn = signedIn, checked = true,
                choice = ZukuChoice(saved("model", ai), saved("effort", ai), saved("label", ai))
            )
        }
    }

    private suspend fun signedIn(ai: ZukuAi): Boolean {
        val question = when (ai) {
            ZukuAi.CLAUDE -> "auth status --json"
            ZukuAi.CODEX -> "login status"
            ZukuAi.ANTIGRAVITY -> "login --status"
        }
        val outcome = run(ai, question, 40) ?: return false
        return outcome.exitCode == 0 && !Regex("\"loggedIn\"\\s*:\\s*false|not (logged|signed) in", RegexOption.IGNORE_CASE).containsMatchIn(outcome.output)
    }

    private suspend fun run(ai: ZukuAi, words: String, seconds: Int): ZukuOutcome? {
        ZukuCli.prepare(ai)
        return Zuku.shell("${ZukuCli.environment(ai)}\n${ai.program} $words </dev/null", seconds)
    }

    // ---- choosing a model

    private fun saved(what: String, ai: ZukuAi): String = prefs.getString("${what}_${ai.id}", "").orEmpty()

    fun choose(ai: ZukuAi, choice: ZukuChoice) {
        prefs.edit().putString("model_${ai.id}", choice.model).putString("effort_${ai.id}", choice.effort)
            .putString("label_${ai.id}", choice.label).apply()
        update(ai) { it.copy(choice = choice) }
    }

    /** Asks the program which models this account has. */
    suspend fun loadModels(ai: ZukuAi) {
        if (of(ai).loadingModels || of(ai).models.isNotEmpty()) return
        update(ai) { it.copy(loadingModels = true) }
        ZukuLink.open(context, "models-${ai.id}")
        val found = try {
            when (ai) {
                ZukuAi.CLAUDE -> asking(ai, ClaudeSession.TALK + " --no-session-persistence") { cli ->
                    val control = ClaudeControl(cli)
                    reading(cli, { control.took(it) }, control::closed) {
                        ZukuModels.claude(control.ask("initialize")["models"] as? JsonArray)
                    }
                }
                ZukuAi.CODEX -> asking(ai, CodexSession.TALK) { cli ->
                    val rpc = CodexRpc(cli) { _, _ -> }
                    reading(cli, rpc::took, rpc::closed) {
                        rpc.hello()
                        ZukuModels.codex(rpc.ask("model/list") {}["data"] as? JsonArray)
                    }
                }
                ZukuAi.ANTIGRAVITY -> ZukuModels.antigravity(run(ai, "models", 60)?.output.orEmpty())
            }
        } catch (e: Exception) {
            if (e is CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            Diag.warn(TAG, "could not list the models of ${ai.id}", e)
            emptyList()
        } finally {
            update(ai) { it.copy(loadingModels = false) }
            ZukuLink.close(context, "models-${ai.id}")
        }
        update(ai) { it.copy(models = found) }
        // A model its maker has retired would be refused with every message.
        val chosen = of(ai).choice.model
        if (chosen.isNotEmpty() && found.isNotEmpty() && found.none { it.id == chosen }) choose(ai, ZukuChoice())
    }

    private suspend fun <T> asking(ai: ZukuAi, words: String, ask: suspend (ZukuCli) -> T): T {
        val cli = ZukuCli.start(ai, words)
        try {
            return withTimeout(60_000) { ask(cli) }
        } finally {
            cli.close()
        }
    }

    /** Runs [work] while what [cli] says is handed to [take]. */
    private suspend fun <T> reading(
        cli: ZukuCli, take: suspend (JsonObject) -> Any, closed: (String) -> Unit, work: suspend () -> T
    ): T {
        val reader = Zuku.scope.launch { cli.read { take(it) }; closed(cli.trouble()) }
        try {
            return work()
        } finally {
            reader.cancel()
        }
    }

    // ---- installing

    /** What there is to fetch, with the size to show before anything is. */
    suspend fun release(ai: ZukuAi): ZukuRelease = withContext(Dispatchers.IO) {
        when (ai) {
            ZukuAi.CLAUDE -> {
                val base = "https://downloads.claude.ai/claude-code-releases"
                val version = text("$base/latest").trim()
                if (!Regex("[0-9][0-9A-Za-z.-]*").matches(version)) throw IOException("Unexpected version.")
                val build = json("$base/$version/manifest.json").child("platforms").child("linux-arm64-musl")
                ZukuRelease(
                    version,
                    listOf(ZukuFile("$base/$version/linux-arm64-musl/claude", "claude", build.long("size"), build.string("checksum"))) +
                        ZukuAlpine.files(bytes("${ZukuAlpine.REPOSITORY}/APKINDEX.tar.gz"))
                )
            }

            ZukuAi.CODEX -> {
                val release = json("https://api.github.com/repos/openai/codex/releases/latest")
                val assets = (release["assets"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                val files = listOf("codex", "codex-code-mode-host").map { name ->
                    val asset = assets.firstOrNull { it.text("name") == "$name-aarch64-unknown-linux-musl.tar.gz" }
                        ?: throw IOException("The latest Codex has no $name for phones.")
                    ZukuFile(
                        asset.string("browser_download_url"), "$name.tar.gz", asset.long("size"),
                        asset.string("digest").removePrefix("sha256:")
                    )
                }
                ZukuRelease(release.string("tag_name").removePrefix("rust-v"), files)
            }

            ZukuAi.ANTIGRAVITY -> {
                // Google builds this one for Android itself.
                val build = json("https://antigravity-cli-auto-updater-974169037036.us-central1.run.app/manifests/android_arm64.json")
                val url = build.string("url")
                val size = http.newCall(Request.Builder().url(url).head().build()).execute()
                    .use { it.header("Content-Length")?.toLongOrNull() ?: 0L }
                ZukuRelease(build.string("version"), listOf(ZukuFile(url, "antigravity.tar.gz", size, build.string("sha512"), "SHA-512")))
            }
        }
    }

    /** Fetches and installs [release]. Only ever called for a tap on the button that names its size. */
    fun install(ai: ZukuAi, release: ZukuRelease) {
        if (jobs[ai]?.isActive == true) return
        update(ai) { it.copy(progress = 0f, problem = null) }
        jobs[ai] = Zuku.scope.launch {
            val next = "${ai.dir}.new"
            try {
                must("umask 077; mkdir -p ${ZukuAi.BASE} && chmod 700 ${ZukuAi.BASE} && rm -rf $next && mkdir -p $next/lib")
                var done = 0L
                release.files.forEach { file ->
                    fetch(file, "$next/${file.name}") { bytes ->
                        done += bytes
                        if (release.size > 0) update(ai) { it.copy(progress = (done.toFloat() / release.size).coerceAtMost(1f)) }
                    }
                }
                must(
                    when (ai) {
                        ZukuAi.CLAUDE -> "cd $next && for f in *.apk; do tar -xzf \$f -C lib 2>/dev/null; rm -f \$f; done; " +
                            "find lib -mindepth 2 -name '*.so*' -exec mv {} lib/ \\; 2>/dev/null; " +
                            "[ -f lib/ld-musl-aarch64.so.1 ] && chmod 700 lib/ld-musl-aarch64.so.1 claude"
                        ZukuAi.CODEX -> "cd $next && for n in codex codex-code-mode-host; do tar -xzf \$n.tar.gz && rm \$n.tar.gz && " +
                            "mv \$n-aarch64-unknown-linux-musl \$n && chmod 700 \$n || exit 1; done"
                        ZukuAi.ANTIGRAVITY -> "cd $next && tar -xzf antigravity.tar.gz && rm antigravity.tar.gz && chmod 700 antigravity"
                    }
                )
                must("printf %s ${ZukuCatalog.quote(release.version)} > $next/version && rm -rf ${ai.dir} && mv $next ${ai.dir}")
                // A program that is there and does not start is not installed, whatever its hash.
                val works = run(ai, "--version", 60)
                if (works?.exitCode != 0) {
                    Zuku.shell("rm -rf ${ai.dir}", 60)
                    throw IOException("It does not start on this phone: ${works?.output?.trim()?.take(300)}")
                }
                update(ai) { it.copy(progress = null, models = emptyList()) }
                check(ai)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.warn(TAG, "could not install ${ai.id}", e)
                Zuku.shell("rm -rf $next", 30)
                update(ai) { it.copy(progress = null, problem = e.message ?: e.toString()) }
            }
        }
    }

    fun cancelInstall(ai: ZukuAi) {
        jobs.remove(ai)?.cancel()
        update(ai) { it.copy(progress = null) }
        Zuku.scope.launch { Zuku.shell("rm -rf ${ai.dir}.new", 30) }
    }

    /** Takes the program off the phone, and the account with it. */
    suspend fun remove(ai: ZukuAi) {
        signOut(ai)
        Zuku.shell("rm -rf ${ai.dir} ${ai.dir}.*", 60)
        check(ai)
    }

    suspend fun signOut(ai: ZukuAi) {
        when (ai) {
            ZukuAi.CLAUDE -> run(ai, "auth logout", 30)
            ZukuAi.CODEX -> run(ai, "logout", 30)
            ZukuAi.ANTIGRAVITY -> Zuku.shell("rm -f ${ZukuAi.HOME}/.gemini/jetski-standalone-oauth-token*", 10)
        }
        update(ai) { it.copy(models = emptyList()) }
        check(ai)
    }

    private suspend fun must(command: String) {
        val outcome = Zuku.shell(command, 180) ?: throw IOException(ZukuRunner.NO_SHIZUKU)
        if (outcome.exitCode != 0) throw IOException(outcome.output.trim().take(300).ifEmpty { "exit code ${outcome.exitCode}" })
    }

    /** Hashes what arrives while it is written, so that what was checked is what is there. */
    internal suspend fun fetch(file: ZukuFile, to: String, progress: (Int) -> Unit) = withContext(Dispatchers.IO) {
        val process = newShellProcess("umask 077; cat > ${ZukuCatalog.quote(to)}") ?: throw IOException(ZukuRunner.NO_SHIZUKU)
        try {
            val digest = MessageDigest.getInstance(file.algorithm)
            val kept = if (file.algorithm == ZukuAlpine.HASH) ByteArrayOutputStream() else null
            http.newCall(Request.Builder().url(file.url).build()).execute().use { response ->
                if (!response.isSuccessful) throw IOException("${file.name}: the server answered ${response.code}")
                val input = response.body!!.byteStream()
                val buffer = ByteArray(256 * 1024)
                process.outputStream.use { output ->
                    while (true) {
                        ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        kept?.write(buffer, 0, read)
                        progress(read)
                    }
                }
            }
            val matches = if (kept != null) ZukuAlpine.matches(kept.toByteArray(), file.hash)
            else digest.digest().joinToString("") { "%02x".format(it) }.equals(file.hash, ignoreCase = true)
            if (!matches) throw IOException("${file.name} is not the file its maker published. It was not used.")
            if (process.waitFor() != 0) throw IOException("${file.name} could not be written. Is there space left?")
        } finally {
            runCatching { process.destroy() }
        }
    }

    internal fun bytes(url: String): ByteArray = http.newCall(Request.Builder().url(url).build()).execute().use {
        if (!it.isSuccessful) throw IOException("${it.request.url.host} answered ${it.code}")
        it.body!!.bytes()
    }

    private fun text(url: String) = String(bytes(url))
    private fun json(url: String) = Json.parseToJsonElement(text(url)) as JsonObject

    // ---- signing in

    private interface Login {
        suspend fun code(text: String)
        fun close()
    }

    fun signIn(ai: ZukuAi) {
        cancelSignIn(ai)
        update(ai) { it.copy(signIn = ZukuSignIn.Starting) }
        jobs[ai] = Zuku.scope.launch {
            // The programs reach their makers through the link, so it has to be open.
            ZukuLink.open(context, "sign-in")
            try {
                when (ai) {
                    ZukuAi.CLAUDE -> claude()
                    ZukuAi.CODEX -> codex()
                    ZukuAi.ANTIGRAVITY -> antigravity()
                }
                update(ai) { it.copy(signIn = ZukuSignIn.None, models = emptyList()) }
                check(ai)
            } catch (e: Exception) {
                if (e is CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                update(ai) { it.copy(signIn = ZukuSignIn.Failed(e.message ?: e.toString())) }
            } finally {
                login?.close()
                login = null
                ZukuLink.close(context, "sign-in")
            }
        }
    }

    fun cancelSignIn(ai: ZukuAi) {
        jobs.remove(ai)?.cancel()
        login?.close()
        login = null
        update(ai) { it.copy(signIn = ZukuSignIn.None) }
    }

    /** The code the maker's page showed, as the person typed it. */
    fun enterCode(ai: ZukuAi, code: String) {
        val current = login ?: return
        Zuku.scope.launch {
            runCatching { current.code(code.trim()) }
                .onFailure { error -> update(ai) { it.copy(signIn = ZukuSignIn.Failed(error.message ?: error.toString())) } }
        }
    }

    private suspend fun claude() {
        val cli = ZukuCli.start(ZukuAi.CLAUDE, ClaudeSession.TALK + " --no-session-persistence")
        val control = ClaudeControl(cli)
        login = object : Login {
            override suspend fun code(text: String) {
                control.ask("claude_oauth_callback") {
                    put("authorizationCode", text.substringBefore('#'))
                    put("state", text.substringAfter('#', ""))
                }
            }
            override fun close() = cli.close()
        }
        reading(cli, { control.took(it) }, control::closed) {
            withTimeout(60_000) {
                control.ask("initialize")
                val urls = control.ask("claude_authenticate") { put("loginWithClaudeAi", true) }
                val url = urls.string("manualUrl")
                update(ZukuAi.CLAUDE) { it.copy(signIn = ZukuSignIn.PasteHere(url)) }
            }
            withTimeout(LOGIN_MS) { control.ask("claude_oauth_wait_for_completion") }
        }
    }

    private suspend fun codex() {
        val cli = ZukuCli.start(ZukuAi.CODEX, CodexSession.TALK)
        login = object : Login {
            override suspend fun code(text: String) = Unit
            override fun close() = cli.close()
        }
        val finished = CompletableDeferred<Unit>()
        val rpc = CodexRpc(cli) { method, params ->
            if (method == "account/login/completed") {
                if (params.text("success") == "true") finished.complete(Unit)
                else finished.completeExceptionally(IOException(params.text("error") ?: "It did not work."))
            }
        }
        reading(cli, rpc::took, { why -> rpc.closed(why); finished.completeExceptionally(IOException(why)) }) {
            withTimeout(60_000) {
                rpc.hello()
                val answer = rpc.ask("account/login/start") { put("type", "chatgptDeviceCode") }
                update(ZukuAi.CODEX) {
                    it.copy(signIn = ZukuSignIn.TypeThere(answer.string("verificationUrl"), answer.string("userCode")))
                }
            }
            withTimeout(LOGIN_MS) { finished.await() }
        }
    }

    private suspend fun antigravity() = withContext(Dispatchers.IO) {
        val cli = ZukuCli.start(ZukuAi.ANTIGRAVITY, "login --no-browser", together = true)
        login = object : Login {
            override suspend fun code(text: String) = cli.send(text)
            override fun close() = cli.close()
        }
        // It asks in the middle of a line, so this reads what is there and not whole lines.
        val said = StringBuilder()
        val buffer = CharArray(1024)
        val reader = cli.process.inputStream.reader()
        while (true) {
            val read = try { reader.read(buffer) } catch (e: IOException) { -1 }
            if (read < 0) break
            said.append(buffer, 0, read)
            val url = LOGIN_URL.find(said)?.value
            if (url != null && of(ZukuAi.ANTIGRAVITY).signIn == ZukuSignIn.Starting) {
                update(ZukuAi.ANTIGRAVITY) { it.copy(signIn = ZukuSignIn.PasteHere(url)) }
            }
        }
        ensureActive()
        if (cli.process.waitFor() != 0) {
            throw IOException(said.lines().lastOrNull { it.isNotBlank() && "https://" !in it }?.trim() ?: "It did not work.")
        }
    }
}

/**
 * The one Linux library Claude's program needs to start, from Alpine Linux: musl, which is both its C
 * library and its loader.
 *
 * Alpine names a package by a hash of its description, and the description holds the hash of what
 * is inside, so both links of that chain are followed here. The release is one that is finished.
 */
internal object ZukuAlpine {
    const val REPOSITORY = "https://dl-cdn.alpinelinux.org/alpine/v3.20/main/aarch64"
    const val HASH = "SHA-1"
    private val PACKAGES = listOf("musl")

    fun files(index: ByteArray): List<ZukuFile> {
        val text = tar(GZIPInputStream(ByteArrayInputStream(index)))["APKINDEX"]?.let { String(it) }
            ?: throw IOException("Alpine's list could not be read.")
        val packages = text.split("\n\n").map { entry ->
            entry.lines().filter { it.length > 2 && it[1] == ':' }.associate { it[0] to it.substring(2) }
        }
        return PACKAGES.map { name ->
            val found = packages.firstOrNull { it['P'] == name } ?: throw IOException("Alpine has no $name.")
            ZukuFile(
                "$REPOSITORY/$name-${found['V']}.apk".replace("+", "%2B"), "$name.apk",
                found['S']?.toLongOrNull() ?: 0, found['C'].orEmpty(), HASH
            )
        }
    }

    /** Whether [file] is the package Alpine's list calls [id]. */
    fun matches(file: ByteArray, id: String): Boolean {
        val parts = members(file)
        if (parts.size < 2 || !id.startsWith("Q1")) return false
        val (control, data) = parts.takeLast(2)
        val named = base64(MessageDigest.getInstance(HASH).digest(control)) == id.removePrefix("Q1")
        val inside = tar(GZIPInputStream(ByteArrayInputStream(control)))[".PKGINFO"]?.let { String(it) }.orEmpty()
            .lineSequence().firstOrNull { it.startsWith("datahash = ") }?.removePrefix("datahash = ")?.trim()
        val hash = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        return named && inside == hash
    }

    private fun base64(bytes: ByteArray): String = okio.ByteString.of(*bytes).base64()

    /** A package is several gzip files one after another: signature, description, contents. */
    internal fun members(file: ByteArray): List<ByteArray> = buildList {
        var start = 0
        while (start + 18 <= file.size) {
            val inflater = Inflater(true)
            try {
                var at = start + 10
                val flags = file[start + 3].toInt()
                if (flags and 4 != 0) at += 2 + (file[at].toInt() and 255) + ((file[at + 1].toInt() and 255) shl 8)
                if (flags and 8 != 0) { while (file[at++].toInt() != 0) Unit }
                if (flags and 16 != 0) { while (file[at++].toInt() != 0) Unit }
                if (flags and 2 != 0) at += 2
                inflater.setInput(file, at, file.size - at)
                val sink = ByteArray(64 * 1024)
                while (!inflater.finished()) if (inflater.inflate(sink) == 0 && !inflater.finished()) return@buildList
                val end = at + inflater.bytesRead.toInt() + 8
                if (end > file.size) return@buildList
                add(file.copyOfRange(start, end))
                start = end
            } finally {
                inflater.end()
            }
        }
    }

    /** The files of a tar, which may lack its end as the ones in these packages do. */
    internal fun tar(input: InputStream): Map<String, ByteArray> = buildMap {
        val bytes = input.readBytes()
        var at = 0
        while (at + 512 <= bytes.size) {
            fun field(from: Int, length: Int) = String(bytes, at + from, length, Charsets.ISO_8859_1).substringBefore('\u0000').trim()
            val name = field(0, 100)
            if (name.isEmpty()) { at += 512; continue }
            val size = field(124, 12).toInt(8)
            put(name, bytes.copyOfRange(at + 512, minOf(at + 512 + size, bytes.size)))
            at += 512 + (size + 511) / 512 * 512
        }
    }
}
