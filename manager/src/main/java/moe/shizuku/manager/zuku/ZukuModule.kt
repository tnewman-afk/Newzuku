package moe.shizuku.manager.zuku

import java.security.MessageDigest
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.start.StopGuard
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A Zuku Module: a name, what sets it off, and a list of steps a person can read.
 *
 * It is data and not code on purpose. The AI writes it, the editor changes it and the runner runs
 * it, and all three see the same list, so there is no program behind the list that could do
 * something the list does not say. What the ready-made steps cannot do goes in a `script` step,
 * which is part of the list too and has to say in plain words what it does.
 */
data class ZukuModule(
    val id: String,
    val name: String,
    val description: String = "",
    val kind: ZukuKind = ZukuKind.ACTION,
    val triggers: List<ZukuTrigger> = emptyList(),
    val steps: List<ZukuStep> = emptyList(),
    /** What switching it off does. Only a [ZukuKind.SWITCH] has these. */
    val undo: List<ZukuStep> = emptyList(),
    /** An SVG for its tile, its widget and the list. Empty for the icon every module has. */
    val icon: String = ""
)

enum class ZukuKind(val id: String) {
    /** Runs its steps when set off, and is then finished. */
    ACTION("action"),

    /** Stays on: [ZukuModule.steps] switch it on and [ZukuModule.undo] switch it off. */
    SWITCH("switch")
}

data class ZukuStep(
    val type: String,
    val values: Map<String, String> = emptyMap(),
    /** Kept in the list and not run, which is how a step is tried without. */
    val skip: Boolean = false,
    val then: List<ZukuStep> = emptyList(),
    val otherwise: List<ZukuStep> = emptyList()
)

data class ZukuTrigger(val type: String, val values: Map<String, String> = emptyMap())

/** Everything wrong with a module, said so that a person or an AI can put it right. */
class ZukuFormatException(val problems: List<String>) :
    IllegalArgumentException(problems.joinToString("\n"))

/** Reads and writes the module file. */
object ZukuCodec {

    const val MAX_STEPS = 200
    private const val MAX_DEPTH = 6
    private const val MAX_TEXT = 64 * 1024

    private val json = Json { prettyPrint = true; isLenient = true }
    private val idShape = Regex("[a-z0-9][a-z0-9-]{0,47}")

    fun encode(module: ZukuModule): String = json.encodeToString(
        JsonObject.serializer(),
        buildJsonObject {
            put("id", module.id)
            put("name", module.name)
            if (module.description.isNotBlank()) put("description", module.description)
            if (module.icon.isNotBlank()) put("icon", module.icon)
            behaviour(module).forEach { (key, value) -> put(key, value) }
        }
    )

    /**
     * What a module does, as one short string: two modules with the same one do the same thing.
     *
     * This is what an approval is given to. The name, the description and the icon are left out, so
     * that renaming a module does not ask again, and everything that can change what runs is in.
     */
    fun fingerprint(module: ZukuModule): String =
        MessageDigest.getInstance("SHA-256")
            .digest(JsonObject(behaviour(module)).toString().toByteArray())
            .joinToString("") { "%02x".format(it) }

    private fun behaviour(module: ZukuModule): Map<String, JsonElement> = buildMap {
        put("kind", JsonPrimitive(module.kind.id))
        put("triggers", JsonArray(module.triggers.map { entry("on", it.type, it.values) }))
        put("steps", JsonArray(module.steps.map(::step)))
        if (module.kind == ZukuKind.SWITCH) put("undo", JsonArray(module.undo.map(::step)))
    }

    private fun step(step: ZukuStep): JsonObject = JsonObject(
        entry("do", step.type, step.values) + buildMap {
            if (step.skip) put("skip", JsonPrimitive(true))
            if (step.then.isNotEmpty()) put("then", JsonArray(step.then.map(::step)))
            if (step.otherwise.isNotEmpty()) put("else", JsonArray(step.otherwise.map(::step)))
        }
    )

    private fun entry(key: String, type: String, values: Map<String, String>) = JsonObject(
        mapOf<String, JsonElement>(key to JsonPrimitive(type)) +
            values.toSortedMap().mapValues { JsonPrimitive(it.value) }
    )

    /** Reads [text], or throws [ZukuFormatException] naming every problem at once. */
    fun decode(text: String): ZukuModule {
        if (text.length > MAX_TEXT) throw ZukuFormatException(listOf("The module is larger than 64 KB."))
        val root = runCatching { json.parseToJsonElement(text) as JsonObject }.getOrElse {
            throw ZukuFormatException(listOf("This is not a JSON object: ${it.message?.lineSequence()?.first()}"))
        }
        return decode(root)
    }

    fun decode(root: JsonObject): ZukuModule {
        val problems = mutableListOf<String>()
        val name = root.text("name").orEmpty().trim()
        if (name.isEmpty()) problems += "name: give the module a name."

        val kind = when (val id = root.text("kind") ?: ZukuKind.ACTION.id) {
            ZukuKind.ACTION.id -> ZukuKind.ACTION
            ZukuKind.SWITCH.id -> ZukuKind.SWITCH
            else -> ZukuKind.ACTION.also { problems += "kind: \"$id\" is not \"action\" or \"switch\"." }
        }

        val module = ZukuModule(
            id = root.text("id")?.takeIf(idShape::matches) ?: slug(name),
            name = name.take(80),
            description = root.text("description").orEmpty().trim().take(1000),
            kind = kind,
            triggers = root.list("triggers", problems).mapIndexed { index, it ->
                trigger(it, "triggers[$index]", problems)
            },
            steps = steps(root, "steps", "steps", problems, 0),
            undo = if (kind == ZukuKind.SWITCH) steps(root, "undo", "undo", problems, 0) else emptyList(),
            icon = root.text("icon").orEmpty().trim()
        )
        problems += check(module)
        if (problems.isNotEmpty()) throw ZukuFormatException(problems.distinct())
        return module
    }

    /** What is wrong with a module that was put together in the editor. */
    fun check(module: ZukuModule): List<String> = buildList {
        if (module.name.isBlank()) add("name: give the module a name.")
        if (module.icon.isNotBlank()) ZukuIcon.problem(module.icon)?.let { add("icon: $it") }
        if (module.steps.isEmpty()) add("steps: add at least one step.")
        if (module.kind == ZukuKind.SWITCH && module.undo.isEmpty()) {
            add("undo: a switch needs the steps that switch it off again.")
        }
        if (count(module.steps) + count(module.undo) > MAX_STEPS) add("steps: more than $MAX_STEPS steps.")
        module.triggers.forEachIndexed { index, trigger ->
            val type = ZukuCatalog.trigger(trigger.type)
            if (type == null) {
                add("triggers[$index]: \"${trigger.type}\" is not one of ${ZukuCatalog.triggers.joinToString { it.id }}.")
            } else {
                ZukuCatalog.fields(trigger).mapNotNullTo(this) { it.problem(trigger.values, "triggers[$index]") }
                // It runs with nobody there to be asked, so what is asked about does not belong in it.
                if (trigger.type == "watch" && StopGuard.commandStops(ZukuCatalog.watched(trigger), BuildConfig.APPLICATION_ID)) {
                    add("triggers[$index].code: this would stop Shizuku. Only a step may do that.")
                }
            }
        }
        checkSteps(module.steps, "steps")
        checkSteps(module.undo, "undo")
    }

    private fun MutableList<String>.checkSteps(steps: List<ZukuStep>, path: String) {
        steps.forEachIndexed { index, step ->
            val at = "$path[$index]"
            val type = ZukuCatalog.step(step.type)
            if (type == null) {
                add("$at: \"${step.type}\" is not one of ${ZukuCatalog.steps.joinToString { it.id }}.")
                return@forEachIndexed
            }
            ZukuCatalog.fields(step).mapNotNullTo(this) { it.problem(step.values, at) }
            type.check(step)?.let { add("$at: $it") }
            if (type.container && step.then.isEmpty()) add("$at.then: add the steps to run.")
            checkSteps(step.then, "$at.then")
            checkSteps(step.otherwise, "$at.else")
        }
    }

    private fun count(steps: List<ZukuStep>): Int =
        steps.sumOf { 1 + count(it.then) + count(it.otherwise) }

    private fun steps(
        parent: JsonObject,
        key: String,
        path: String,
        problems: MutableList<String>,
        depth: Int
    ): List<ZukuStep> {
        if (depth > MAX_DEPTH) {
            problems += "$path: steps are nested more than $MAX_DEPTH deep."
            return emptyList()
        }
        return parent.list(key, problems).mapIndexed { index, it ->
            val at = "$path[$index]"
            val type = it.text("do").orEmpty()
            val values = it.values(STEP_KEYS)
            it.unknown(ZukuCatalog.step(type)?.let { found -> ZukuInputs.with(found.fields, values) }, STEP_KEYS, at, problems)
            ZukuStep(
                type = type,
                values = values,
                skip = it.text("skip") == "true",
                then = steps(it, "then", "$at.then", problems, depth + 1),
                otherwise = steps(it, "else", "$at.else", problems, depth + 1)
            )
        }
    }

    private fun trigger(from: JsonObject, path: String, problems: MutableList<String>): ZukuTrigger {
        val type = from.text("on").orEmpty()
        val values = from.values(TRIGGER_KEYS)
        from.unknown(ZukuCatalog.trigger(type)?.let { ZukuInputs.with(it.fields, values) }, TRIGGER_KEYS, path, problems)
        return ZukuTrigger(type, values)
    }

    private val STEP_KEYS = setOf("do", "skip", "then", "else")
    private val TRIGGER_KEYS = setOf("on")

    /** A field nobody reads is a wish the module would silently not carry out, so it is said. */
    private fun JsonObject.unknown(
        fields: List<ZukuField>?,
        own: Set<String>,
        path: String,
        problems: MutableList<String>
    ) {
        if (fields == null) return
        (keys - own - fields.map { it.key }.toSet()).forEach {
            problems += "$path: \"$it\" is not a field here. It has: ${fields.joinToString { f -> f.key }}."
        }
    }

    private fun JsonObject.values(own: Set<String>): Map<String, String> =
        (keys - own).mapNotNull { key -> text(key)?.let { key to it } }.toMap()

    /** A string, a number or a boolean: an AI writes `true` where a person would type "true". */
    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.content?.takeUnless { this[key].toString() == "null" }

    private fun JsonObject.list(key: String, problems: MutableList<String>): List<JsonObject> {
        val value = this[key] ?: return emptyList()
        val list = (value as? JsonArray)?.filterIsInstance<JsonObject>()
        if (list == null || list.size != (value as JsonArray).size) {
            problems += "$key: this has to be a list of objects."
        }
        return list.orEmpty()
    }

    fun slug(name: String): String = name.lowercase()
        .replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).trim('-').ifEmpty { "module" }
}
