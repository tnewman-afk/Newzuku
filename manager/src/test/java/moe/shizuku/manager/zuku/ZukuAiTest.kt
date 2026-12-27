package moe.shizuku.manager.zuku

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Calendar
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZukuAiTest {

    private fun step(app: String) = ZukuStep("stop_app", mapOf("app" to app))

    // ---- the models each program lists

    @Test
    fun `antigravity's levels are put back together into one model`() {
        val models = ZukuModels.antigravity(
            """
            gemini-4-neon-xhigh           Gemini Neon (XHigh)
            gemini-4-neon-low             Gemini Neon (Low)
            gemini-pro-orchestrator       Orchestrator (Carbon)
            """.trimIndent()
        )
        assertEquals(listOf("gemini-4-neon", "gemini-pro-orchestrator"), models.map { it.id })
        assertEquals("Gemini Neon", models[0].label)
        assertEquals(listOf("low", "xhigh"), models[0].efforts)
        assertEquals("Orchestrator (Carbon)", models[1].label)

        assertEquals("gemini-4-neon-xhigh", ZukuModels.antigravitySlug(ZukuChoice("gemini-4-neon", "xhigh"), models))
        // Without a level the bare name is not one it knows.
        assertEquals("gemini-4-neon-low", ZukuModels.antigravitySlug(ZukuChoice("gemini-4-neon"), models))
        assertEquals("gemini-pro-orchestrator", ZukuModels.antigravitySlug(ZukuChoice("gemini-pro-orchestrator", "high"), models))
        assertNull(ZukuModels.antigravitySlug(ZukuChoice(), models))
    }

    @Test
    fun `codex and claude say their models and levels`() {
        fun list(text: String) = Json.parseToJsonElement(text) as JsonArray
        val codex = ZukuModels.codex(
            list(
                """[{"id":"a","model":"a","displayName":"A","description":"d","isDefault":true,"hidden":false,
                "supportedReasoningEfforts":[{"reasoningEffort":"low","description":""},{"reasoningEffort":"high","description":""}]},
                {"id":"b","model":"b","hidden":true}]"""
            )
        )
        assertEquals(listOf(ZukuModel("a", "A", "d", listOf("low", "high"), true)), codex)
        val claude = ZukuModels.claude(list("""[{"value":"default","displayName":"Default"},{"value":"opus","displayName":"Opus","supportedEffortLevels":["low","max"]}]"""))
        assertTrue(claude[0].isDefault)
        assertEquals(listOf("low", "max"), claude[1].efforts)
    }

    // ---- the link

    private fun mcp() = ZukuMcp(
        listOf(
            ZukuTool("echo", "Says it back.", mapOf("text" to ("string" to "What to say."))) { ZukuAnswer(it.getValue("text").toString()) },
            ZukuTool("fall", "Falls over.") { error("broken") }
        ),
        "hello"
    )

    @Test
    fun `it speaks the protocol`() = runBlocking {
        val mcp = mcp()
        fun ask(text: String) = runBlocking { mcp.handle(text) }.orEmpty()
        assertTrue("\"protocolVersion\":\"2025-03-26\"" in ask("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}"""))
        assertTrue("\"protocolVersion\":\"2025-11-25\"" in ask("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"1999"}}"""))
        assertNull(mcp.handle("""{"jsonrpc":"2.0","method":"notifications/initialized"}"""))
        assertTrue("\"required\":[\"text\"]" in ask("""{"jsonrpc":"2.0","id":"x","method":"tools/list"}"""))
        assertTrue("\"isError\":false" in ask("""{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"echo","arguments":{"text":"hi"}}}"""))
        assertTrue("Missing: text" in ask("""{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"echo"}}"""))
        assertTrue(ask("""{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"fall"}}""").let { "broken" in it && "\"isError\":true" in it })
        assertTrue("-32601" in ask("""{"jsonrpc":"2.0","id":3,"method":"nope"}"""))
        assertTrue("-32700" in ask("not json"))
    }

    @Test
    fun `nobody gets in without the token, and no web page with it`() {
        val server = ZukuLinkServer(0, { ZukuLinkServer.same(it, "secret") }, mcp()::handle).also { it.start() }
        try {
            fun code(token: String?, path: String = "/mcp", more: HttpURLConnection.() -> Unit = {}): Int {
                val connection = URL("http://127.0.0.1:${server.boundPort}$path").openConnection() as HttpURLConnection
                connection.requestMethod = "POST"
                connection.doOutput = true
                token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
                connection.more()
                connection.outputStream.use { it.write("""{"jsonrpc":"2.0","id":1,"method":"ping"}""".toByteArray()) }
                return connection.responseCode
            }
            assertEquals(200, code("secret"))
            assertEquals(200, code("secret") { setChunkedStreamingMode(8) })
            assertEquals(401, code(null))
            assertEquals(401, code("wrong"))
            assertEquals(401, code(""))
            assertEquals(404, code("secret", "/other"))
        } finally {
            server.stop()
        }
        // HttpURLConnection will not send these two, so they are sent by hand.
        val second = ZukuLinkServer(0, { ZukuLinkServer.same(it, "secret") }, mcp()::handle).also { it.start() }
        try {
            fun first(request: String) = java.net.Socket("127.0.0.1", second.boundPort).use {
                it.getOutputStream().write(request.replace("\n", "\r\n").toByteArray())
                it.getInputStream().bufferedReader().readLine()
            }
            assertTrue("403" in first("POST /mcp HTTP/1.1\nHost: evil.example:80\nAuthorization: Bearer secret\nContent-Length: 0\n\n"))
            assertTrue("403" in first("POST /mcp HTTP/1.1\nHost: 127.0.0.1:1\nOrigin: https://evil.example\nAuthorization: Bearer secret\nContent-Length: 0\n\n"))
        } finally {
            second.stop()
        }
    }

    @Test
    fun `connections are only passed on to the makers`() {
        assertTrue(ZukuLinkServer.allowed("api.anthropic.com"))
        assertTrue(ZukuLinkServer.allowed("chatgpt.com"))
        assertFalse(ZukuLinkServer.allowed("evilanthropic.com"))
        assertFalse(ZukuLinkServer.allowed("anthropic.com.evil.example"))
        assertFalse(ZukuLinkServer.allowed("192.168.1.1"))
        assertFalse(ZukuLinkServer.same("", ""))
    }

    @Test
    fun `with full access a connection may go anywhere`() {
        assertEquals("example.com" to 443, ZukuLinkServer.target("Example.com:443", anywhere = true))
        assertEquals("example.com" to 8080, ZukuLinkServer.target("example.com:8080", anywhere = true))
        assertEquals("::1" to 443, ZukuLinkServer.target("[::1]:443", anywhere = true))
        assertNull(ZukuLinkServer.target("example.com", anywhere = true))
        assertNull(ZukuLinkServer.target("example.com:99999", anywhere = true))
        assertNull(ZukuLinkServer.target(":443", anywhere = true))
        // Without it only to the makers, and only the usual way.
        assertEquals("api.anthropic.com" to 443, ZukuLinkServer.target("api.anthropic.com:443", anywhere = false))
        assertNull(ZukuLinkServer.target("example.com:443", anywhere = false))
        assertNull(ZukuLinkServer.target("api.anthropic.com:80", anywhere = false))
    }

    // ---- the packages from Termux and Ubuntu

    @Test
    fun `a package is found in the list with its hash`() {
        val index = "Package: proot-distro\nFilename: pool/d.deb\nSHA256: 11\n\nPackage: proot\nVersion: 5\nFilename: pool/p.deb\nSHA256: 22\n"
        assertEquals("pool/p.deb" to "22", ZukuLinux.listed(index, "proot"))
        assertNull(ZukuLinux.listed(index, "libtalloc"))
    }

    @Test
    fun `the newest Ubuntu for this processor is taken`() {
        val (a, b, c) = listOf("a", "b", "c").map { it.repeat(64) }
        val sums = "$a *ubuntu-base-24.04.3-base-arm64.tar.gz\n$b *ubuntu-base-24.04.10-base-arm64.tar.gz\n$c *ubuntu-base-24.04.11-base-amd64.tar.gz\n"
        assertEquals("ubuntu-base-24.04.10-base-arm64.tar.gz" to b, ZukuLinux.newest(sums, "arm64"))
        assertNull(ZukuLinux.newest(sums, "riscv64"))
    }

    @Test
    fun `what is in a Debian package comes out of it`() {
        val packed = ByteArrayOutputStream().also { out ->
            org.tukaani.xz.XZOutputStream(out, org.tukaani.xz.LZMA2Options()).use { it.write(tar("./usr/bin/proot", "program".toByteArray())) }
        }.toByteArray()
        fun member(name: String, content: ByteArray) =
            (name.padEnd(16) + "0".padEnd(32) + content.size.toString().padEnd(10) + "`\n").toByteArray() + content + ByteArray(content.size % 2)
        val deb = "!<arch>\n".toByteArray() + member("debian-binary", "2.0".toByteArray()) + member("data.tar.xz", packed)
        assertEquals("program", String(ZukuLinux.contents(deb).getValue("./usr/bin/proot")))
        assertTrue(runCatching { ZukuLinux.contents("nothing".toByteArray()) }.isFailure)
    }

    @Test
    fun `a command reaches Linux as it was written`() {
        assertEquals("exec sh ${ZukuLinux.DIR}/enter.sh 'echo '\\''a'\\'' \$b'", ZukuLinux.command("echo 'a' \$b"))
        assertTrue("/root/jobs/job-1.log" in ZukuLinux.command("make", "job-1"))
        // And Android's own shell, in a group that can be ended as a whole.
        assertTrue(ZukuTools.stoppable("echo 'a'").startsWith("setsid sh -c 'echo '\\''a'\\''' </dev/null &\nP=\$!\n"))
    }

    // ---- the packages from Alpine

    private fun gzip(bytes: ByteArray) = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()

    private fun tar(name: String, content: ByteArray): ByteArray {
        val header = ByteArray(512)
        name.toByteArray().copyInto(header)
        content.size.toString(8).padStart(11, '0').toByteArray().copyInto(header, 124)
        return header + content + ByteArray((512 - content.size % 512) % 512)
    }

    @Test
    fun `a package is only taken when it is the one that was listed`() {
        val data = gzip(tar("lib/a.so", "library".toByteArray()))
        val hash = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        val control = gzip(tar(".PKGINFO", "pkgname = a\ndatahash = $hash\n".toByteArray()))
        val signature = gzip(tar(".SIGN.RSA.x", "s".toByteArray()))
        val id = "Q1" + java.util.Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest(control))

        assertEquals(3, ZukuAlpine.members(signature + control + data).size)
        assertTrue(ZukuAlpine.matches(signature + control + data, id))
        assertFalse(ZukuAlpine.matches(signature + control + gzip(tar("lib/a.so", "other".toByteArray())), id))
        assertFalse(ZukuAlpine.matches(signature + gzip(tar(".PKGINFO", "datahash = $hash".toByteArray())) + data, id))
        assertFalse(ZukuAlpine.matches(ByteArray(0), id))
    }

    // ---- editing a list with lists in it

    @Test
    fun `steps inside steps can be added, moved and taken out`() {
        val inner = ZukuStep("if", mapOf("check" to "charging"), then = listOf(step("a.a"), step("b.b")))
        val steps = listOf(step("c.c"), inner)
        assertEquals(
            listOf(listOf(0), listOf(1), listOf(1, 0, 0), listOf(1, 0, 1), listOf(1, 0, 2), listOf(1, 1, 0)),
            ZukuTree.rows(steps).map { it.path }
        )
        assertEquals(listOf("b.b", "a.a"), ZukuTree.move(steps, listOf(1, 0, 0), 1)[1].then.map { it.values["app"] })
        assertEquals(steps, ZukuTree.move(steps, listOf(1, 0, 0), -1))
        assertEquals(listOf("d.d"), ZukuTree.insert(steps, listOf(1, 1, 0), step("d.d"))[1].otherwise.map { it.values["app"] })
        assertEquals(1, ZukuTree.remove(steps, listOf(1, 0, 1))[1].then.size)
        assertEquals("e.e", ZukuTree.replace(steps, listOf(0), step("e.e"))[0].values["app"])
    }

    // ---- times

    @Test
    fun `the next time is today, tomorrow or the next of its days`() {
        // A Saturday, at noon.
        val now = Calendar.getInstance().apply { clear(); set(2026, Calendar.DECEMBER, 26, 12, 0) }.timeInMillis
        fun next(at: String, days: String = "") = ZukuTriggers.next(ZukuTrigger("time", mapOf("at" to at, "days" to days)), now)
            ?.let { Calendar.getInstance().apply { timeInMillis = it } }
        assertEquals(26, next("13:00")!!.get(Calendar.DAY_OF_MONTH))
        assertEquals(27, next("11:00")!!.get(Calendar.DAY_OF_MONTH))
        assertEquals(27, next("12:00")!!.get(Calendar.DAY_OF_MONTH))
        assertEquals(28, next("13:00", "mon,tue")!!.get(Calendar.DAY_OF_MONTH))
        assertEquals(2, next("11:00", "sat")!!.get(Calendar.DAY_OF_MONTH))
        assertNull(next("25:00"))
    }

    @Test
    fun `the guide names every step and trigger there is`() {
        val guide = ZukuGuide.full()
        ZukuCatalog.steps.forEach { assertTrue(it.id, "\"do\": \"${it.id}\"" in guide) }
        ZukuCatalog.triggers.forEach { assertTrue(it.id, "\"on\": \"${it.id}\"" in guide) }
        ZukuTools.all.map { it.name }.filter { it != "guide" && it != "get_module" && it != "list_modules" }.forEach { assertTrue(it, "`$it`" in guide) }
        // And its own example is one that would be taken.
        ZukuCodec.decode(guide.substringAfter("## Example").substringBefore("# How to work").trim())
    }
}
