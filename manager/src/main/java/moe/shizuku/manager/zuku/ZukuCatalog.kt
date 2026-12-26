package moe.shizuku.manager.zuku

/** How a field is asked for in the editor, and what it may hold. */
enum class ZukuFieldType { APP, PERMISSION, YES_NO, TEXT, NUMBER, CHOICE, TIME, DAYS, CODE }

data class ZukuField(
    val key: String,
    val label: String,
    val type: ZukuFieldType,
    val required: Boolean = true,
    val default: String = "",
    val choices: List<String> = emptyList(),
    val range: IntRange = 0..Int.MAX_VALUE,
    val help: String = ""
) {
    fun read(values: Map<String, String>): String = values[key] ?: default

    /** What is wrong with this field of [values], or null. */
    fun problem(values: Map<String, String>, path: String): String? {
        val value = read(values)
        if (value.isBlank()) return "$path.$key: this is needed ($label).".takeIf { required }
        val expected = when (type) {
            ZukuFieldType.APP -> "a package name such as com.example.app".takeIf { !PACKAGE.matches(value) }
            ZukuFieldType.PERMISSION ->
                "a permission such as android.permission.CAMERA".takeIf { !NAME.matches(value) }
            ZukuFieldType.YES_NO -> "true or false".takeIf { value != "true" && value != "false" }
            ZukuFieldType.NUMBER ->
                "a number from ${range.first} to ${range.last}".takeIf { value.toIntOrNull() !in range }
            ZukuFieldType.CHOICE -> "one of ${choices.joinToString()}".takeIf { value !in choices }
            ZukuFieldType.TIME -> "a time such as 07:30".takeIf { !TIME.matches(value) }
            ZukuFieldType.DAYS -> "days such as mon,tue,wed".takeIf {
                value.split(',').any { day -> day.trim() !in ZukuCatalog.DAYS }
            }
            ZukuFieldType.TEXT, ZukuFieldType.CODE -> null
        }
        return expected?.let { "$path.$key: \"${value.take(60)}\" is not $it." }
    }

    companion object {
        val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(?:[.][A-Za-z][A-Za-z0-9_]*)*")
        val NAME = Regex("[A-Za-z][A-Za-z0-9_.]*")
        val TIME = Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")
    }
}

/** What the sentences and the commands are made from. */
class ZukuValues(
    private val step: Map<String, String>,
    private val fields: List<ZukuField>,
    /** The Android user the app runs as, which the commands have to name. */
    val user: Int = 0,
    /** An app's own name for its package, where it is known. */
    private val label: (String) -> String = { it }
) {
    operator fun get(key: String): String = fields.firstOrNull { it.key == key }?.read(step).orEmpty()
    fun yes(key: String): Boolean = get(key) == "true"
    fun app(key: String = "app"): String = label(get(key))
    fun int(key: String): Int = get(key).toIntOrNull() ?: 0

    /** The `says` of a script with what was filled in standing in its places. */
    fun sentence(): String = ZukuInputs.PLACE.replace(get("says")) { found ->
        val key = found.groupValues[1]
        val value = get(key)
        when (fields.firstOrNull { it.key == key }?.type) {
            ZukuFieldType.APP -> label(value)
            ZukuFieldType.YES_NO -> if (value == "true") "on" else "off"
            else -> value
        }.ifEmpty { "\u2026" }
    }

    /** The `code` of a script, with a shell variable in front for everything that was filled in. */
    fun script(): String = ZukuInputs.of(get("says")).joinToString("") { "${it.key}=${ZukuCatalog.quote(get(it.key))}\n" } + get("code")
}

/**
 * The fields a script brings itself.
 *
 * This is how there can be a step nobody thought of here. "Set the refresh rate to {rate:number} Hz"
 * is a new building block: it reads like the others, its number is a field like theirs, and its
 * code finds the number in $rate. Whoever changes the number never has to see the code.
 */
object ZukuInputs {

    val PLACE = Regex("\\{([a-z][a-z0-9_]*)(?::([^{}]+))?\\}")

    fun of(says: String): List<ZukuField> = PLACE.findAll(says).map { found ->
        val (key, kind) = found.destructured
        val label = key.replace('_', ' ').replaceFirstChar { it.uppercase() }
        when {
            "|" in kind -> ZukuField(key, label, ZukuFieldType.CHOICE, choices = kind.split("|").map { it.trim() }.filter { it.isNotEmpty() })
            kind == "app" -> ZukuField(key, label, ZukuFieldType.APP)
            kind == "permission" -> ZukuField(key, label, ZukuFieldType.PERMISSION)
            kind == "number" -> ZukuField(key, label, ZukuFieldType.NUMBER, range = Int.MIN_VALUE..Int.MAX_VALUE)
            kind == "switch" -> ZukuField(key, label, ZukuFieldType.YES_NO, default = "true")
            kind == "time" -> ZukuField(key, label, ZukuFieldType.TIME)
            else -> ZukuField(key, label, ZukuFieldType.TEXT)
        }
    }.distinctBy { it.key }.toList()

    /** [own] and the ones that `says` in [values] brings. Its own fields keep their names. */
    fun with(own: List<ZukuField>, values: Map<String, String>): List<ZukuField> {
        if (own.none { it.key == "says" }) return own
        return of(values["says"].orEmpty()).filter { new -> own.none { it.key == new.key } } + own
    }
}

class ZukuStepType(
    val id: String,
    val title: String,
    val help: String,
    val fields: List<ZukuField>,
    val container: Boolean = false,
    /** What this step does, as a sentence. This is what a person approves. */
    val says: (ZukuValues) -> String,
    /** A rule the fields cannot say one at a time. */
    val check: (ZukuStep) -> String? = { null },
    /** The step that takes this one back, or null when it cannot be told. */
    val reverse: (ZukuStep) -> ZukuStep? = { null },
    /** The shell command, or null for a step the app does itself. */
    val command: (ZukuValues) -> String? = { null }
)

class ZukuTriggerType(
    val id: String,
    val title: String,
    val help: String,
    val fields: List<ZukuField> = emptyList(),
    val says: (ZukuValues) -> String
)

/**
 * The steps and the triggers there are.
 *
 * One list for the editor, the runner and the guide the AI is given, so none of them can know a
 * step the others do not. Every value that reaches a command has been checked by its field or is
 * quoted here; the only text that is run as it was written is the one in a `script`.
 */
object ZukuCatalog {

    val DAYS = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")

    private val app = ZukuField("app", "App", ZukuFieldType.APP)
    private fun yesNo(key: String, label: String) =
        ZukuField(key, label, ZukuFieldType.YES_NO, default = "true")

    private val says = ZukuField(
        "says", "What it does, in plain words", ZukuFieldType.TEXT,
        help = "One sentence a person can understand. It is shown instead of the code. " +
            "Anything they may want to change goes in braces and becomes a field."
    )
    private val code = ZukuField(
        "code", "Shell script", ZukuFieldType.CODE,
        help = "Runs as shell through Shizuku with sh. Exit code 0 means it worked. " +
            "What set the module off is in \$EVENT, and every field in braces is a variable with its name."
    )

    fun quote(text: String): String = "'" + text.replace("'", "'\\''") + "'"

    private fun flip(key: String): (ZukuStep) -> ZukuStep? = { step ->
        val now = step.values[key] ?: "true"
        step.copy(values = step.values + (key to (now != "true").toString()))
    }

    private fun toggle(id: String, name: String, command: (Boolean) -> String) = ZukuStepType(
        id = id,
        title = "Turn $name on or off",
        help = "Turns $name on or off.",
        fields = listOf(yesNo("on", "On")),
        says = { "Turn $name ${if (it.yes("on")) "on" else "off"}" },
        reverse = flip("on"),
        command = { command(it.yes("on")) }
    )

    val steps: List<ZukuStepType> = listOf(
        ZukuStepType(
            id = "autostart",
            title = "Allow or block autostart",
            help = "Whether an app may start by itself in the background. Also sets Xiaomi's own Autostart switch.",
            fields = listOf(app, yesNo("allow", "Allow")),
            says = { "${if (it.yes("allow")) "Allow" else "Stop"} ${it.app()} ${if (it.yes("allow")) "to start by itself" else "starting by itself"}" },
            reverse = flip("allow"),
            command = {
                val set = "cmd appops set --user ${it.user} ${it["app"]}"
                val xiaomi = "[ -n \"\$(getprop ro.miui.ui.version.name)\$(getprop ro.mi.os.version.name)\" ]"
                // Xiaomi keeps its own Autostart switch as app op 10008, which no other phone has.
                // Elsewhere the nearest thing is running in the background at all, and on a Xiaomi
                // that one is only ever put back: taking it away does more than their switch does.
                if (it.yes("allow")) "$set RUN_ANY_IN_BACKGROUND allow && if $xiaomi; then $set 10008 allow; fi"
                else "if $xiaomi; then $set 10008 ignore; else $set RUN_ANY_IN_BACKGROUND ignore; fi"
            }
        ),
        ZukuStepType(
            id = "permission",
            title = "Give or remove a permission",
            help = "Gives an app a permission, or takes it away. The app has to ask for that permission itself.",
            fields = listOf(app, ZukuField("permission", "Permission", ZukuFieldType.PERMISSION), yesNo("allow", "Give it")),
            says = {
                val name = readable(it["permission"])
                if (it.yes("allow")) "Give ${it.app()} the $name permission" else "Take the $name permission away from ${it.app()}"
            },
            reverse = flip("allow"),
            command = { "pm ${if (it.yes("allow")) "grant" else "revoke"} --user ${it.user} ${it["app"]} ${it["permission"]}" }
        ),
        ZukuStepType(
            id = "appop",
            title = "Change a special access",
            help = "Sets one of an app's app ops, such as SYSTEM_ALERT_WINDOW (draw over other apps), " +
                "GET_USAGE_STATS, WRITE_SETTINGS or RUN_IN_BACKGROUND.",
            fields = listOf(
                app,
                ZukuField("op", "App op", ZukuFieldType.PERMISSION),
                ZukuField("mode", "Set to", ZukuFieldType.CHOICE, default = "allow", choices = listOf("allow", "ignore", "deny", "foreground", "default"))
            ),
            says = { "Set ${readable(it["op"])} to \"${it["mode"]}\" for ${it.app()}" },
            command = { "cmd appops set --user ${it.user} ${it["app"]} ${it["op"]} ${it["mode"]}" }
        ),
        ZukuStepType(
            id = "battery",
            title = "Battery limits",
            help = "Whether Android may put an app to sleep to save battery.",
            fields = listOf(app, yesNo("unrestricted", "No limits")),
            says = { if (it.yes("unrestricted")) "Remove battery limits for ${it.app()}" else "Put battery limits back on ${it.app()}" },
            reverse = flip("unrestricted"),
            command = { "cmd deviceidle whitelist ${if (it.yes("unrestricted")) "+" else "-"}${it["app"]}" }
        ),
        ZukuStepType(
            id = "open_app",
            title = "Open an app",
            help = "Opens an app, as tapping its icon does.",
            fields = listOf(app),
            says = { "Open ${it.app()}" },
            command = {
                "target=\$(cmd package resolve-activity --brief --user ${it.user} -a android.intent.action.MAIN " +
                    "-c android.intent.category.LAUNCHER ${it["app"]} | tail -n 1); " +
                    "case \"\$target\" in */*) am start --user ${it.user} -n \"\$target\" ;; " +
                    "*) echo 'This app has nothing to open.'; exit 1 ;; esac"
            }
        ),
        ZukuStepType(
            id = "stop_app",
            title = "Force stop an app",
            help = "Closes an app completely, as Force stop does.",
            fields = listOf(app),
            says = { "Force stop ${it.app()}" },
            command = { "am force-stop --user ${it.user} ${it["app"]}" }
        ),
        ZukuStepType(
            id = "freeze_app",
            title = "Freeze or unfreeze an app",
            help = "A frozen app keeps its data and cannot run or be seen until it is unfrozen.",
            fields = listOf(app, yesNo("frozen", "Frozen")),
            says = { "${if (it.yes("frozen")) "Freeze" else "Unfreeze"} ${it.app()}" },
            reverse = flip("frozen"),
            command = { "pm ${if (it.yes("frozen")) "disable-user" else "enable"} --user ${it.user} ${it["app"]}" }
        ),
        ZukuStepType(
            id = "setting",
            title = "Change an Android setting",
            help = "Writes a value to Android's settings. Leave the value out to delete the setting.",
            fields = listOf(
                ZukuField("table", "Table", ZukuFieldType.CHOICE, default = "system", choices = listOf("system", "secure", "global")),
                ZukuField("key", "Setting", ZukuFieldType.PERMISSION, help = "Such as screen_brightness."),
                ZukuField("value", "Value", ZukuFieldType.TEXT, required = false)
            ),
            says = {
                if (it["value"].isEmpty()) "Delete the Android setting ${it["key"]}"
                else "Set the Android setting ${it["key"]} to ${it["value"]}"
            },
            command = {
                if (it["value"].isEmpty()) "settings --user ${it.user} delete ${it["table"]} ${it["key"]}"
                else "settings --user ${it.user} put ${it["table"]} ${it["key"]} ${quote(it["value"])}"
            }
        ),
        toggle("wifi", "Wi-Fi") { "svc wifi ${if (it) "enable" else "disable"}" },
        toggle("mobile_data", "mobile data") { "svc data ${if (it) "enable" else "disable"}" },
        toggle("bluetooth", "Bluetooth") {
            val word = if (it) "enable" else "disable"
            "cmd bluetooth_manager $word || svc bluetooth $word"
        },
        ZukuStepType(
            id = "notify",
            title = "Show a notification",
            help = "Shows a notification from Newzuku.",
            fields = listOf(
                ZukuField("title", "Title", ZukuFieldType.TEXT),
                ZukuField("text", "Text", ZukuFieldType.TEXT, required = false)
            ),
            says = { "Show the notification \"${it["title"]}\"" }
        ),
        ZukuStepType(
            id = "wait",
            title = "Wait",
            help = "Waits before the next step.",
            fields = listOf(ZukuField("seconds", "Seconds", ZukuFieldType.NUMBER, default = "1", range = 1..300)),
            says = { "Wait ${it["seconds"]} ${if (it.int("seconds") == 1) "second" else "seconds"}" }
        ),
        ZukuStepType(
            id = "if",
            title = "Only if…",
            help = "Runs the steps in \"then\" when the check is true, and the ones in \"else\" when it is not.",
            fields = listOf(
                ZukuField(
                    "check", "Check", ZukuFieldType.CHOICE, default = "app_open",
                    choices = listOf("app_open", "charging", "screen_on", "wifi_on", "battery_below", "script"),
                    help = "app_open needs app, battery_below needs value, script needs says and code."
                ),
                app.copy(required = false),
                ZukuField("value", "Battery percent", ZukuFieldType.NUMBER, required = false, range = 1..100),
                says.copy(required = false),
                code.copy(required = false, help = "Exit code 0 means true.")
            ),
            container = true,
            says = {
                when (it["check"]) {
                    "app_open" -> "If ${it.app()} is on screen"
                    "charging" -> "If the phone is charging"
                    "screen_on" -> "If the screen is on"
                    "wifi_on" -> "If Wi-Fi is on"
                    "battery_below" -> "If the battery is below ${it["value"]}%"
                    else -> "If ${it.sentence()}"
                }
            },
            check = { step ->
                val has = { key: String -> !step.values[key].isNullOrBlank() }
                when (step.values["check"] ?: "app_open") {
                    "app_open" -> "app_open needs \"app\".".takeIf { !has("app") }
                    "battery_below" -> "battery_below needs \"value\".".takeIf { !has("value") }
                    "script" -> "script needs \"says\" and \"code\".".takeIf { !has("says") || !has("code") }
                    else -> null
                }
            },
            command = {
                when (it["check"]) {
                    "app_open" -> "dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity' | grep -qF ' ${it["app"]}/'"
                    "charging" -> "dumpsys battery | grep -qE '(AC|USB|Wireless|Dock) powered: true'"
                    "screen_on" -> "dumpsys power | grep -q 'mWakefulness=Awake'"
                    "wifi_on" -> "[ \"\$(settings get global wifi_on)\" != 0 ]"
                    "battery_below" -> "[ \"\$(dumpsys battery | sed -n 's/^ *level: //p' | head -n 1)\" -lt ${it.int("value")} ]"
                    else -> it.script()
                }
            }
        ),
        ZukuStepType(
            id = "repeat",
            title = "Repeat",
            help = "Runs the steps in \"then\" more than once.",
            fields = listOf(ZukuField("times", "Times", ZukuFieldType.NUMBER, default = "2", range = 1..100)),
            container = true,
            says = { "Do this ${it["times"]} times" }
        ),
        ZukuStepType(
            id = "script",
            title = "Custom script",
            help = "Anything the other steps cannot do: a shell script with everything Shizuku is allowed to do.",
            fields = listOf(
                says, code,
                ZukuField("seconds", "Stop after (seconds)", ZukuFieldType.NUMBER, default = "60", range = 1..600)
            ),
            says = { it.sentence() },
            command = { it.script() }
        ),
        ZukuStepType(
            id = "show",
            title = "Show something on the widget",
            help = "Runs a script and shows the first line it prints on this module's widget and tile, " +
                "such as a temperature or how much data is left.",
            fields = listOf(says, code),
            says = { "Show on the widget: ${it.sentence()}" },
            command = { it.script() }
        )
    )

    val triggers: List<ZukuTriggerType> = listOf(
        ZukuTriggerType(
            id = "time",
            title = "At a time",
            help = "Every day at a time, or only on some days.",
            fields = listOf(
                ZukuField("at", "Time", ZukuFieldType.TIME),
                ZukuField("days", "Days", ZukuFieldType.DAYS, required = false, help = "Leave out for every day.")
            ),
            says = { "At ${it["at"]} ${it["days"].ifBlank { "every day" }.replace(",", ", ")}" }
        ),
        ZukuTriggerType(
            id = "shizuku_start",
            title = "When Shizuku starts",
            help = "Once each time the Shizuku service has started, which includes after a restart of the phone.",
            says = { "When Shizuku starts" }
        ),
        ZukuTriggerType(
            id = "watch",
            title = "When a script says so",
            help = "For anything else. The script keeps running, and every line it prints sets the module off, " +
                "with that line in \$EVENT. Sleep between checks so that it does not use the battery.",
            fields = listOf(says.copy(help = "When this happens, in plain words."), code),
            says = { "When ${it.sentence()}" }
        )
    )

    private val stepsById = steps.associateBy { it.id }
    private val triggersById = triggers.associateBy { it.id }

    fun step(id: String): ZukuStepType? = stepsById[id]
    fun trigger(id: String): ZukuTriggerType? = triggersById[id]

    fun says(step: ZukuStep, label: (String) -> String = { it }): String {
        val type = step(step.type) ?: return step.type
        return type.says(ZukuValues(step.values, fields(step), label = label))
    }

    fun says(trigger: ZukuTrigger, label: (String) -> String = { it }): String {
        val type = trigger(trigger.type) ?: return trigger.type
        return type.says(ZukuValues(trigger.values, fields(trigger), label = label))
    }

    /** What [step] asks for: the fields of its type, and the ones its own sentence brings. */
    fun fields(step: ZukuStep): List<ZukuField> = ZukuInputs.with(step(step.type)?.fields.orEmpty(), step.values)
    fun fields(trigger: ZukuTrigger): List<ZukuField> = ZukuInputs.with(trigger(trigger.type)?.fields.orEmpty(), trigger.values)

    /** The script a `watch` trigger keeps running. */
    fun watched(trigger: ZukuTrigger): String = ZukuValues(trigger.values, fields(trigger)).script()

    /** The command [step] runs, or null when the app does it itself. */
    fun command(step: ZukuStep, user: Int): String? {
        val type = step(step.type) ?: return null
        return type.command(ZukuValues(step.values, fields(step), user))
    }

    /** android.permission.READ_CONTACTS as "read contacts". */
    fun readable(name: String): String = name.substringAfterLast('.').replace('_', ' ').lowercase()

    /**
     * The steps that take [steps] back, last one first. A step that cannot be worked out is left
     * out and counted, so that whoever asked can say there is something left to add.
     */
    fun reverse(steps: List<ZukuStep>): Pair<List<ZukuStep>, Int> {
        val back = steps.asReversed().map { step(it.type)?.reverse?.invoke(it) }
        return back.filterNotNull() to back.count { it == null }
    }

    /** Every command in [steps], the nested ones too, for the check on what could stop Shizuku. */
    fun commands(steps: List<ZukuStep>, user: Int): List<String> = steps.filterNot { it.skip }.flatMap {
        listOfNotNull(command(it, user)) + commands(it.then, user) + commands(it.otherwise, user)
    }
}
