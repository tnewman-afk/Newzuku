package moe.shizuku.manager.zuku

import moe.shizuku.manager.start.StopGuard

/** What the runner needs from the phone, so that it can be tested without one. */
interface ZukuHost {
    val user: Int

    /** Runs [command] as shell. Null when Shizuku is not there to run it. */
    suspend fun shell(command: String, seconds: Int): ZukuOutcome?
    suspend fun pause(seconds: Int)
    fun notify(title: String, text: String)
    fun label(app: String): String

    /** Puts [text] on the widget of the module that runs. */
    fun show(text: String)
}

data class ZukuOutcome(val exitCode: Int, val output: String)

/** One step as it went. */
data class ZukuLine(val says: String, val ok: Boolean, val output: String = "", val depth: Int = 0)

data class ZukuReport(val ok: Boolean, val lines: List<ZukuLine>) {
    /** The first thing that went wrong, for a toast or a notification. */
    val failure: ZukuLine? get() = lines.firstOrNull { !it.ok }

    fun text(): String = lines.joinToString("\n") { line ->
        "  ".repeat(line.depth) + (if (line.ok) "OK      " else "FAILED  ") + line.says +
            line.output.takeIf { it.isNotBlank() }?.let { "\n" + it.trimEnd().prependIndent("  ".repeat(line.depth) + "        ") }.orEmpty()
    }
}

/** Runs a list of steps, one after another, and says how each one went. */
class ZukuRunner(private val host: ZukuHost, private val event: String = "") {

    private val lines = mutableListOf<ZukuLine>()
    private var budget = MAX_RUN

    /**
     * Runs [steps]. A step that fails ends the run, because the ones after it were written for a
     * phone on which it worked. [carryOn] is for switching something off: there, stopping half way
     * would leave the rest of it on.
     */
    suspend fun run(steps: List<ZukuStep>, carryOn: Boolean = false): ZukuReport {
        lines.clear()
        budget = MAX_RUN
        runAll(steps, carryOn, 0)
        return ZukuReport(lines.all { it.ok }, lines.toList())
    }

    private suspend fun runAll(steps: List<ZukuStep>, carryOn: Boolean, depth: Int): Boolean {
        var ok = true
        for (step in steps) {
            if (step.skip) continue
            if (budget-- <= 0) {
                lines += ZukuLine("Stopped after $MAX_RUN steps", false, depth = depth)
                return false
            }
            if (!runOne(step, carryOn, depth)) {
                ok = false
                if (!carryOn) return false
            }
        }
        return ok
    }

    private suspend fun runOne(step: ZukuStep, carryOn: Boolean, depth: Int): Boolean {
        val type = ZukuCatalog.step(step.type)
            ?: return fail(step.type, "Newzuku does not know this step.", depth)
        val values = ZukuValues(step.values, ZukuCatalog.fields(step), host.user, host::label)
        val says = type.says(values)

        when (step.type) {
            "wait" -> host.pause(values.int("seconds"))
            "notify" -> host.notify(values["title"], values["text"])
            "repeat" -> {
                lines += ZukuLine(says, true, depth = depth)
                repeat(values.int("times")) { if (!runAll(step.then, carryOn, depth + 1)) return false }
                return true
            }

            "if" -> {
                val outcome = shell(type.command(values).orEmpty(), DEFAULT_SECONDS)
                    ?: return fail(says, NO_SHIZUKU, depth)
                val met = outcome.exitCode == 0
                lines += ZukuLine(says, true, if (met) "Yes" else "No", depth)
                return runAll(if (met) step.then else step.otherwise, carryOn, depth + 1)
            }

            else -> {
                val seconds = values.int("seconds").takeIf { it > 0 } ?: DEFAULT_SECONDS
                val outcome = shell(type.command(values).orEmpty(), seconds)
                    ?: return fail(says, NO_SHIZUKU, depth)
                if (step.type == "show" && outcome.exitCode == 0) {
                    host.show(outcome.output.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim().take(80))
                }
                lines += ZukuLine(says, outcome.exitCode == 0, outcome.output, depth)
                return outcome.exitCode == 0
            }
        }
        lines += ZukuLine(says, true, depth = depth)
        return true
    }

    private suspend fun shell(command: String, seconds: Int): ZukuOutcome? =
        host.shell("export EVENT=${ZukuCatalog.quote(event)}\n$command", seconds)

    private fun fail(says: String, why: String, depth: Int): Boolean {
        lines += ZukuLine(says, false, why, depth)
        return false
    }

    companion object {
        const val DEFAULT_SECONDS = 60
        private const val MAX_RUN = 1000
        const val NO_SHIZUKU = "Shizuku is not running."

        /**
         * Whether [steps] hold a step that is known to end the Shizuku service.
         *
         * The same rule the app's own shell has, asked of what each step would run, so a module is
         * no way round the question the rest of the app asks.
         */
        fun stopsShizuku(steps: List<ZukuStep>, ownPackage: String, user: Int = 0): Boolean =
            steps.any { stops(it, ownPackage, user) }

        private fun stops(step: ZukuStep, own: String, user: Int): Boolean {
            if (step.skip) return false
            val endsApp = step.type in setOf("stop_app", "freeze_app") && step.values["app"] == own
            return endsApp || ZukuCatalog.command(step, user)?.let { StopGuard.commandStops(it, own) } == true ||
                step.then.any { stops(it, own, user) } || step.otherwise.any { stops(it, own, user) }
        }
    }
}
