package moe.shizuku.manager.zuku

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ZukuModuleTest {

    private val example = """
        {
          "name": "Music on the go",
          "kind": "switch",
          "triggers": [{"on": "time", "at": "07:30", "days": "mon,fri"}],
          "steps": [
            {"do": "autostart", "app": "com.example.music", "allow": true},
            {"do": "permission", "app": "com.example.music", "permission": "android.permission.RECORD_AUDIO", "allow": true},
            {"do": "if", "check": "charging", "then": [{"do": "notify", "title": "Ready"}]}
          ],
          "undo": [{"do": "autostart", "app": "com.example.music", "allow": false}]
        }
    """

    private class Phone(val exits: (String) -> Int? = { 0 }) : ZukuHost {
        val ran = mutableListOf<String>()
        val shown = mutableListOf<String>()
        var onWidget = ""
        override val user = 0
        override suspend fun shell(command: String, seconds: Int): ZukuOutcome? {
            ran += command
            return exits(command)?.let { ZukuOutcome(it, "\n36 degrees\nmore") }
        }
        override suspend fun pause(seconds: Int) { ran += "pause $seconds" }
        override fun notify(title: String, text: String) { shown += title }
        override fun show(text: String) { onWidget = text }
        override fun label(app: String) = if (app == "com.example.music") "Music" else app
    }

    private fun problems(text: String): List<String> = try {
        ZukuCodec.decode(text)
        fail("expected a problem").let { emptyList() }
    } catch (e: ZukuFormatException) {
        e.problems
    }

    @Test
    fun `a module comes back from its file as it was`() {
        val module = ZukuCodec.decode(example)
        assertEquals("music-on-the-go", module.id)
        assertEquals(module, ZukuCodec.decode(ZukuCodec.encode(module)))
    }

    @Test
    fun `every step reads as a sentence with the name of the app`() {
        val phone = Phone()
        val said = ZukuCodec.decode(example).steps.map { ZukuCatalog.says(it, phone::label) }
        assertEquals(
            listOf("Allow Music to start by itself", "Give Music the record audio permission", "If the phone is charging"),
            said
        )
    }

    @Test
    fun `everything wrong is said at once and where it is`() {
        val found = problems(
            """{"name": "x", "steps": [{"do": "autostart", "app": "not a package"}, {"do": "fly"},
               {"do": "wait", "seconds": 9999}, {"do": "stop_app", "app": "a.b", "why": "x"}]}"""
        )
        assertTrue(found.any { it.startsWith("steps[0].app") })
        assertTrue(found.any { it.startsWith("steps[1]") && "fly" in it })
        assertTrue(found.any { it.startsWith("steps[2].seconds") })
        assertTrue(found.any { it.startsWith("steps[3]") && "why" in it })
    }

    @Test
    fun `a script has to say what it does`() {
        assertTrue(problems("""{"name": "x", "steps": [{"do": "script", "code": "id"}]}""").any { "says" in it })
    }

    @Test
    fun `a script that waits may not stop Shizuku, because nobody would be asked`() {
        fun watch(code: String) = """{"name": "x", "triggers": [{"on": "watch", "says": "it is time", "code": "$code"}],
            "steps": [{"do": "wait"}]}"""
        assertTrue(problems(watch("sleep 5; settings put global adb_enabled 0")).any { "Shizuku" in it })
        ZukuCodec.decode(watch("sleep 5; echo now"))
    }

    @Test
    fun `a switch needs a way back`() {
        assertTrue(
            problems("""{"name": "x", "kind": "switch", "steps": [{"do": "wifi", "on": true}]}""")
                .any { it.startsWith("undo") }
        )
    }

    @Test
    fun `a value cannot break out of its command`() {
        val step = ZukuStep("setting", mapOf("table" to "system", "key" to "a", "value" to "1'; reboot; '"))
        assertEquals("settings --user 0 put system a '1'\\''; reboot; '\\'''", ZukuCatalog.command(step, 0))
        // An app or a permission is not quoted, so what it may be is checked instead.
        assertTrue(problems("""{"name": "x", "steps": [{"do": "stop_app", "app": "a.b; reboot"}]}""").isNotEmpty())
        assertTrue(
            problems("""{"name": "x", "steps": [{"do": "permission", "app": "a.b", "permission": "x y", "allow": true}]}""").isNotEmpty()
        )
    }

    @Test
    fun `the approval changes with what runs and not with the name`() {
        val module = ZukuCodec.decode(example)
        val print = ZukuCodec.fingerprint(module)
        assertEquals(print, ZukuCodec.fingerprint(module.copy(name = "Other", description = "d")))
        assertNotEquals(print, ZukuCodec.fingerprint(module.copy(steps = module.steps.drop(1))))
        assertNotEquals(print, ZukuCodec.fingerprint(module.copy(undo = emptyList())))
        assertNotEquals(print, ZukuCodec.fingerprint(module.copy(triggers = emptyList())))
    }

    @Test
    fun `the way back is worked out where it can be`() {
        val (back, missing) = ZukuCatalog.reverse(
            listOf(
                ZukuStep("wifi", mapOf("on" to "true")),
                ZukuStep("open_app", mapOf("app" to "a.b")),
                ZukuStep("freeze_app", mapOf("app" to "a.b", "frozen" to "false"))
            )
        )
        assertEquals(listOf("freeze_app", "wifi"), back.map { it.type })
        assertEquals("true", back[0].values["frozen"])
        assertEquals("false", back[1].values["on"])
        assertEquals(1, missing)
    }

    @Test
    fun `a step that fails ends the run, but not when switching off`() = runBlocking {
        val steps = listOf(ZukuStep("stop_app", mapOf("app" to "a.b")), ZukuStep("wifi", mapOf("on" to "false")))
        val first = Phone { if ("force-stop" in it) 1 else 0 }
        val report = ZukuRunner(first).run(steps)
        assertFalse(report.ok)
        assertEquals(1, first.ran.size)

        val second = Phone { if ("force-stop" in it) 1 else 0 }
        assertFalse(ZukuRunner(second).run(steps, carryOn = true).ok)
        assertEquals(2, second.ran.size)
    }

    @Test
    fun `checks, repeats and skipped steps`() = runBlocking {
        val phone = Phone { if ("dumpsys battery" in it) 1 else 0 }
        val report = ZukuRunner(phone).run(
            listOf(
                ZukuStep(
                    "if", mapOf("check" to "charging"),
                    then = listOf(ZukuStep("notify", mapOf("title" to "yes"))),
                    otherwise = listOf(ZukuStep("notify", mapOf("title" to "no")))
                ),
                ZukuStep("repeat", mapOf("times" to "3"), then = listOf(ZukuStep("wait", mapOf("seconds" to "2")))),
                ZukuStep("notify", mapOf("title" to "skipped"), skip = true)
            )
        )
        assertTrue(report.ok)
        assertEquals(listOf("no"), phone.shown)
        assertEquals(3, phone.ran.count { it == "pause 2" })
    }

    @Test
    fun `without Shizuku a run says so`() = runBlocking {
        val report = ZukuRunner(Phone { null }).run(listOf(ZukuStep("wifi", mapOf("on" to "true"))))
        assertEquals(ZukuRunner.NO_SHIZUKU, report.failure?.output)
    }

    @Test
    fun `what set it off reaches a script and cannot run by itself`() = runBlocking {
        val phone = Phone()
        ZukuRunner(phone, "it's; reboot").run(listOf(ZukuStep("script", mapOf("says" to "x", "code" to "echo \$EVENT"))))
        assertEquals("export EVENT='it'\\''s; reboot'\necho \$EVENT", phone.ran.single())
    }

    @Test
    fun `a step that would stop Shizuku is found, also inside another one`() {
        fun stops(vararg steps: ZukuStep) = ZukuRunner.stopsShizuku(steps.toList(), "moe.own")
        val usbOff = ZukuStep("setting", mapOf("table" to "global", "key" to "adb_enabled", "value" to "0"))
        assertTrue(stops(usbOff))
        assertTrue(stops(ZukuStep("repeat", mapOf("times" to "1"), then = listOf(usbOff))))
        assertTrue(stops(ZukuStep("if", mapOf("check" to "charging"), otherwise = listOf(usbOff))))
        assertTrue(stops(ZukuStep("stop_app", mapOf("app" to "moe.own"))))
        assertTrue(stops(ZukuStep("script", mapOf("says" to "x", "code" to "sleep 1; reboot"))))
        assertFalse(stops(usbOff.copy(skip = true)))
        assertFalse(stops(ZukuStep("stop_app", mapOf("app" to "moe.other"))))
        assertFalse(stops(usbOff.copy(values = usbOff.values + ("value" to "1"))))
    }

    // ---- steps nobody thought of here

    private val made = """{"name": "x", "steps": [{"do": "script",
        "says": "Run {app:app} at {rate:number} Hz with sound {sound:switch} in {mode:low|high} mode",
        "app": "com.example.music", "rate": 120, "sound": false, "mode": "high", "code": "echo ${'$'}rate"}]}"""

    @Test
    fun `a script can be a building block with fields of its own`() {
        val step = ZukuCodec.decode(made).steps.single()
        assertEquals("Run Music at 120 Hz with sound off in high mode", ZukuCatalog.says(step, Phone()::label))
        assertEquals(
            listOf(ZukuFieldType.APP, ZukuFieldType.NUMBER, ZukuFieldType.YES_NO, ZukuFieldType.CHOICE),
            ZukuCatalog.fields(step).take(4).map { it.type }
        )
        assertEquals(
            "app='com.example.music'\nrate='120'\nsound='false'\nmode='high'\necho \$rate",
            ZukuCatalog.command(step, 0)
        )
        assertEquals(step, ZukuCodec.decode(ZukuCodec.encode(ZukuCodec.decode(made))).steps.single())
    }

    @Test
    fun `its fields are checked like any other and cannot run by themselves`() {
        assertTrue(problems(made.replace("120", "\"fast\"")).any { ".rate" in it })
        assertTrue(problems(made.replace("\"high\"", "\"loud\"")).any { ".mode" in it })
        assertTrue(problems(made.replace("\"rate\": 120, ", "")).any { ".rate" in it })
        val text = ZukuStep("script", mapOf("says" to "Say {words}", "code" to "echo", "words" to "'; reboot; '"))
        assertEquals("words=''\\''; reboot; '\\'''\necho", ZukuCatalog.command(text, 0))
    }

    @Test
    fun `a module can say something on its widget`() = runBlocking {
        val phone = Phone()
        assertTrue(ZukuRunner(phone).run(listOf(ZukuStep("show", mapOf("says" to "the temperature", "code" to "x")))).ok)
        assertEquals("36 degrees", phone.onWidget)
    }
}