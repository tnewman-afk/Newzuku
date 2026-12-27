package moe.shizuku.manager.zuku

import android.os.Build
import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.shizuku.manager.ShizukuApplication
import org.tukaani.xz.XZInputStream

/**
 * A small Ubuntu on the phone, for what Android's own shell has no programs for: compilers, Python,
 * Git, and everything else there is a package of.
 *
 * It is a folder and not a second system. Termux's proot, which many people run a Linux on their
 * phone with, shows that folder to a program as if it were the whole disk. It has no more rights
 * than any other command from here.
 */
object ZukuLinux {

    internal const val DIR = "${ZukuAi.BASE}/linux"
    private const val TERMUX = "https://packages.termux.dev/apt/termux-main"
    private const val UBUNTU = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release"

    /** Goes up when the scripts or the set-up change, and only the scripts are written again. */
    private const val EDITION = "1"

    private val lock = Mutex()

    /** What Termux and Ubuntu call this phone's processor. Null for one that has no Linux here. */
    private val machine: Pair<String, String>?
        get() = when (Build.SUPPORTED_ABIS.firstOrNull()) {
            "arm64-v8a" -> "aarch64" to "arm64"
            "x86_64" -> "x86_64" to "amd64"
            else -> null
        }

    suspend fun installed(): Boolean = Zuku.shell("[ -f $DIR/ready ]", 10)?.exitCode == 0

    /** How much room it takes, or null when it is not there. */
    suspend fun size(): Long? = if (!installed()) null else
        Zuku.shell("du -sk $DIR 2>/dev/null | cut -f1", 120)?.output?.trim()?.toLongOrNull()?.times(1024)

    suspend fun remove() {
        // The folder may hold folders nobody can write to, which a package has made that way.
        Zuku.shell("chmod -R u+rwx $DIR 2>/dev/null; rm -rf $DIR", 300)
    }

    /** Sees to it that it is there, and fetches it the first time. */
    suspend fun open() = lock.withLock {
        val edition = Zuku.shell("cat $DIR/ready", 10) ?: throw IOException(ZukuRunner.NO_SHIZUKU)
        if (edition.exitCode != 0) setUp()
        else if (edition.output.trim() != EDITION) { scripts(); must("echo $EDITION > $DIR/ready") }
    }

    private suspend fun setUp() = withContext(Dispatchers.IO) {
        val (termux, ubuntu) = machine ?: throw IOException("There is no Linux for this phone's processor.")
        must("umask 022; chmod -R u+rwx $DIR 2>/dev/null; rm -rf $DIR; mkdir -p ${ZukuAi.BASE} && chmod 700 ${ZukuAi.BASE} && mkdir -p $DIR/bin $DIR/tmp $DIR/root")
        try {
            val index = String(ZukuAiSetup.bytes("$TERMUX/dists/stable/main/binary-$termux/Packages"))
            PROGRAMS.forEach { (name, files) ->
                val (path, hash) = listed(index, name) ?: throw IOException("Termux has no $name.")
                val file = ZukuAiSetup.bytes("$TERMUX/$path")
                if (sha256(file) != hash) throw IOException("$name is not the file Termux published. It was not used.")
                val inside = contents(file)
                files.forEach { (ending, to) ->
                    // A name without anything behind it is a link to the one that has.
                    val found = inside.entries.firstOrNull { it.key.contains(ending) && it.value.isNotEmpty() }
                        ?: throw IOException("$name has no $to.")
                    ZukuCli.write("$DIR/bin/$to", found.value)
                }
            }
            must("chmod 700 $DIR/bin/*")
            scripts()

            val sums = String(ZukuAiSetup.bytes("$UBUNTU/SHA256SUMS"))
            val (name, hash) = newest(sums, ubuntu) ?: throw IOException("Ubuntu has nothing for $ubuntu.")
            ZukuAiSetup.fetch(ZukuFile("$UBUNTU/$name", name, 0, hash), "$DIR/ubuntu.tar.gz") {}
            // Unpacked through proot, because Android does not allow the hard links that are in it.
            must(
                "cd $DIR && export LD_LIBRARY_PATH=$DIR/bin PROOT_LOADER=$DIR/bin/loader PROOT_LOADER_32=$DIR/bin/loader32 PROOT_TMP_DIR=$DIR/tmp && " +
                    "bin/proot --link2symlink -0 /system/bin/tar -xzf ubuntu.tar.gz -C root && rm ubuntu.tar.gz && " +
                    "mkdir -p root/root/jobs root/usr/local/bin && " +
                    // It cannot ask Android for names, so it asks two that everybody may ask, and then the phone's own.
                    "{ printf 'options timeout:2\\nnameserver 8.8.8.8\\nnameserver 1.1.1.1\\n'; dumpsys connectivity 2>/dev/null | " +
                    "grep -o 'DnsAddresses: \\[[^]]*' | grep -oE '[0-9]+(\\.[0-9]+){3}' | head -n 1 | sed 's/^/nameserver /'; } > root/etc/resolv.conf && " +
                    // Changing to another user, as apt does to download, is one of the things there is no root for.
                    "printf 'APT::Sandbox::User \"root\";\\nAPT::Install-Recommends \"false\";\\nDpkg::Use-Pty \"false\";\\n' > root/etc/apt/apt.conf.d/99newzuku"
            )
            scripts()
            val works = Zuku.shell("exec sh $DIR/enter.sh 'id -u && . /etc/os-release && echo \$ID'", 60)
            if (works?.exitCode != 0 || "ubuntu" !in works.output) {
                throw IOException("Linux does not start on this phone: ${works?.output?.trim()?.take(300)}")
            }
            must("echo $EDITION > $DIR/ready")
        } catch (e: Exception) {
            remove()
            throw e
        }
    }

    private suspend fun scripts() {
        fun asset(name: String) = ShizukuApplication.appContext.assets.open("zuku/$name").use { it.readBytes() }
        ZukuCli.write("$DIR/enter.sh", asset("enter.sh"))
        ZukuCli.write("$DIR/root/usr/local/bin/build-apk", asset("build-apk.sh"))
        must("chmod 755 $DIR/root/usr/local/bin/build-apk")
    }

    /**
     * What to give Android's shell to run [command] in Linux. With [job] it goes on by itself after
     * the answer, and writes what it says to `/root/jobs/JOB.log` in there.
     */
    internal fun command(command: String, job: String? = null): String {
        val inside = ZukuCatalog.quote(command)
        // In place of the shell, so that it is the script that hears of it when this is stopped.
        if (job == null) return "exec sh $DIR/enter.sh $inside"
        return "setsid sh -c 'sh \"\$0\" \"\$1\" > \"\$2\" 2>&1; echo \"[exit code \$?]\" >> \"\$2\"' " +
            "$DIR/enter.sh $inside $DIR/root/root/jobs/$job.log </dev/null >/dev/null 2>&1 &"
    }

    private suspend fun must(command: String) {
        val outcome = Zuku.shell(command, 300) ?: throw IOException(ZukuRunner.NO_SHIZUKU)
        if (outcome.exitCode != 0) throw IOException(outcome.output.trim().takeLast(300).ifEmpty { "exit code ${outcome.exitCode}" })
    }

    // ---- packages

    /** Package to the files taken from it: a part of the name in there, and what it is called here. */
    private val PROGRAMS = mapOf(
        "proot" to mapOf("/bin/proot" to "proot", "/proot/loader32" to "loader32", "/proot/loader" to "loader"),
        "libtalloc" to mapOf("/lib/libtalloc.so.2" to "libtalloc.so.2"),
        "libandroid-shmem" to mapOf("/lib/libandroid-shmem.so" to "libandroid-shmem.so")
    )

    /** Where [name] is and its hash, from the list Debian packages come with. */
    internal fun listed(index: String, name: String): Pair<String, String>? = index.split("\n\n")
        .firstOrNull { it.lineSequence().firstOrNull { line -> line.isNotBlank() } == "Package: $name" }
        ?.lines()?.associate { it.substringBefore(": ") to it.substringAfter(": ").trim() }
        ?.let { (it["Filename"] ?: return null) to (it["SHA256"] ?: return null) }

    /** The latest Ubuntu 24.04 in its list of hashes. */
    internal fun newest(sums: String, machine: String): Pair<String, String>? =
        Regex("([0-9a-f]{64}) \\*?(ubuntu-base-24\\.04\\.?(\\d*)-base-$machine\\.tar\\.gz)").findAll(sums)
            .maxByOrNull { it.groupValues[3].toIntOrNull() ?: 0 }?.let { it.groupValues[2] to it.groupValues[1] }

    /** The files of a Debian package: a row of files, one of which is an archive of the rest. */
    internal fun contents(deb: ByteArray): Map<String, ByteArray> {
        if (!String(deb, 0, minOf(8, deb.size), Charsets.ISO_8859_1).startsWith("!<arch>")) throw IOException("This is not a package.")
        var at = 8
        while (at + 60 <= deb.size) {
            val name = String(deb, at, 16, Charsets.ISO_8859_1).trim().removeSuffix("/")
            val size = String(deb, at + 48, 10, Charsets.ISO_8859_1).trim().toInt()
            at += 60
            if (name == "data.tar.xz") return ZukuAlpine.tar(XZInputStream(ByteArrayInputStream(deb, at, size)))
            at += size + size % 2
        }
        throw IOException("The package has nothing in it.")
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
