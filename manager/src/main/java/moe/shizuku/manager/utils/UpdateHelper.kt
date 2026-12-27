package moe.shizuku.manager.utils

import android.app.ActivityManager
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.decodeFromString
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.ApkUtils.*
import moe.shizuku.manager.zuku.Zuku
import moe.shizuku.manager.zuku.ZukuAccess
import moe.shizuku.manager.zuku.ZukuChat
import okhttp3.Cache
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.security.DigestOutputStream
import java.security.MessageDigest
import rikka.shizuku.Shizuku

/** The `pm install` command the server runs, limited to the user the app runs as. */
internal fun updateInstallCommand(apkSize: Long, userId: Int): String =
    "pm install --user $userId -r -d -S $apkSize"

object UpdateHelper {
    private val app = ShizukuApplication.application
    private val appContext = ShizukuApplication.appContext

    /**
     * With a small cache, so that asking again sends GitHub the mark of the answer that is here
     * already. An unchanged list then comes back as a few bytes and not as the whole of it.
     */
    private val client by lazy {
        OkHttpClient.Builder().cache(Cache(File(appContext.cacheDir, "updates-http"), 1024 * 1024)).build()
    }
    private val json = Json { ignoreUnknownKeys = true }

    data class Version(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val commit: Int = 0,
    ) : Comparable<Version> {
        override fun compareTo(other: Version): Int =
            compareValuesBy(
                this,
                other,
                { it.major },
                { it.minor },
                { it.patch },
                { it.commit },
            )

        override fun toString(): String =
            if (commit == 0)  "$major.$minor.$patch" else "$major.$minor.$patch.r$commit"

        companion object {
            fun parse(tag: String): Version? {
                val regex = Regex("""(\d+)\.(\d+)\.(\d+)(?:\.r(\d+))?""")
                val match = regex.find(tag) ?: return null
                val (major, minor, patch, commit) = match.destructured
                return Version(
                    major.toInt(),
                    minor.toInt(),
                    patch.toInt(),
                    commit.toIntOrNull() ?: 0
                )
            }
        }
    }

    data class Release(
        val version: Version,
        val filename: String,
        val url: String,
        val digest: String,
        val notes: String = ""
    )

    @Serializable
    data class GitHubRelease(
        val tag_name: String,
        val prerelease: Boolean,
        val assets: List<GitHubAsset>,
        val body: String = ""
    )

    @Serializable
    data class GitHubAsset(
        val name: String,
        val browser_download_url: String,
        val digest: String? = null
    )

    private lateinit var latestRelease: Release
    private var fetchedAt = 0L

    /**
     * The outcome of one check. Keeping the failure separate from "nothing newer" is what
     * lets the UI say why a check did not happen - a rate-limited or offline check used to
     * report "You already have the latest version".
     */
    sealed interface CheckResult {
        data object UpToDate : CheckResult
        data class Available(val release: Release) : CheckResult
        data class Failed(val message: String) : CheckResult
    }

    /** A check that failed for a reason worth showing the user, unlike a plain [Exception]. */
    private class UpdateCheckException(message: String, cause: Throwable? = null) :
        Exception(message, cause)

    /**
     * The check without the install, for a screen that shows the notes before downloading.
     * Every failure comes back as [CheckResult.Failed], so the caller can say why nothing
     * happened instead of reporting a silent "up to date".
     */
    suspend fun checkNow(): CheckResult = check()

    /** Whether this build knows of a place its updates are published in. */
    val hasUpdateSource: Boolean get() = BuildConfig.UPDATE_REPO.isNotEmpty()

    fun isCheckForUpdatesEnabled(): Boolean =
        hasUpdateSource && ShizukuSettings.getUpdateMode() != ShizukuSettings.UpdateMode.OFF

    /** A background check as well, used as [update]'s guard; failures are swallowed. */
    suspend fun isUpdateAvailable(): Boolean = check() is CheckResult.Available

    /**
     * The newer release, for a caller that wants to describe it before offering the install.
     * The home card shows its version and notes; null means there is nothing newer to offer.
     */
    suspend fun availableRelease(): Release? = (check() as? CheckResult.Available)?.release

    /**
     * Checks for a release and posts one notification about it.
     *
     * The notification keeps its own record, apart from the card on the home screen: opening the
     * app and seeing the card must not count as having seen a notification. The version is
     * recorded only after the post succeeds, so a denied notification permission can be granted
     * later and the next check will offer it again.
     */
    suspend fun checkAndNotify(): Boolean {
        if (!isCheckForUpdatesEnabled()) {
            UpdateNotifier.cancel(appContext)
            return false
        }

        val result = check()
        if (result !is CheckResult.Available) {
            if (result is CheckResult.UpToDate) UpdateNotifier.cancel(appContext)
            return false
        }

        val release = result.release
        val lastNotified = Version.parse(ShizukuSettings.getLastNotifiedUpdate())
        if (lastNotified != null && release.version <= lastNotified) return false
        if (!UpdateNotifier.notify(appContext, release.version.toString())) return false

        ShizukuSettings.setLastNotifiedUpdate(release.version.toString())
        return true
    }

    /**
     * Asks GitHub for the newest release and compares it with the running version. Every
     * failure is turned into a message instead of an exception so callers can tell a real
     * "up to date" apart from a check that never happened.
     */
    private suspend fun check(): CheckResult =
        try {
            val current = Version.parse(getVersionName())
            val latest = fetchLatestRelease()
            if (current == null || latest.version <= current) CheckResult.UpToDate
            else CheckResult.Available(latest)
        } catch (e: UpdateCheckException) {
            CheckResult.Failed(e.message ?: appContext.getString(R.string.update_check_failed))
        } catch (e: Exception) {
            CheckResult.Failed(appContext.getString(R.string.update_check_failed))
        }

    /** Installs the newest release for the person who has just asked for it, and says how it goes. */
    suspend fun update() {
        val release = availableRelease() ?: return
        say(R.string.update_downloading)
        val apk = try {
            withContext(Dispatchers.IO) { release.download() }
        } catch (e: Exception) {
            Diag.warn(TAG, "the update could not be downloaded", e)
            return say(R.string.update_download_failed)
        }
        val fitting = try {
            withContext(Dispatchers.IO) { fitted(apk) }
        } catch (e: Exception) {
            Diag.warn(TAG, "the update could not be given this copy's name", e)
            return say(R.string.update_failed)
        }

        // The server first: it installs the same file with no confirmation, because it runs as
        // shell. The session installer below is what a phone without a running server gets, and
        // for an app that cannot hold INSTALL_PACKAGES that one always stops at the system's
        // dialog - there is no version of it that does not.
        if (installWithShizuku(release, fitting)) {
            UpdateNotifier.cancel(appContext)
            return say(R.string.update_success)
        }

        appContext.installPackage(fitting) { isSuccess, _ ->
            Toast.makeText(
                appContext, if (isSuccess) R.string.update_success else R.string.update_failed, Toast.LENGTH_SHORT
            ).show()
            if (isSuccess) UpdateNotifier.cancel(appContext)
        }
    }

    private suspend fun say(text: Int) = withContext(Dispatchers.Main) {
        Toast.makeText(appContext, text, Toast.LENGTH_SHORT).show()
    }

    // ---- without anybody asking

    fun isAutoUpdateEnabled(): Boolean = isCheckForUpdatesEnabled() && ShizukuSettings.getAutoUpdate()

    /** What came of [updateByItself]. */
    enum class Unattended {
        /** Installed, not needed, or left to the person. Nothing more to do before the next check. */
        SETTLED,

        /** Not now: the app is in use, or the download did not come through. */
        LATER
    }

    /**
     * Installs the newest release with nobody watching.
     *
     * Only the server can do that, so without one the release is offered in a notification as
     * before. The install ends this process, so it waits for a moment when nobody is looking at the
     * app and nothing is at work in it. A release this phone refuses is offered once and then left
     * alone, and not fetched again twice a day.
     */
    suspend fun updateByItself(): Unattended {
        if (!isAutoUpdateEnabled()) return Unattended.SETTLED
        val release = availableRelease() ?: return Unattended.SETTLED
        val version = release.version.toString()
        if (version == ShizukuSettings.getFailedUpdate() || !Shizuku.pingBinder()) {
            checkAndNotify()
            return Unattended.SETTLED
        }
        if (inUse()) return Unattended.LATER
        val apk = try {
            withContext(Dispatchers.IO) { fitted(release.download()) }
        } catch (e: Exception) {
            Diag.warn(TAG, "the update could not be made ready", e)
            return Unattended.LATER
        }
        if (inUse()) return Unattended.LATER
        if (!installWithShizuku(release, apk)) {
            ShizukuSettings.setFailedUpdate(version)
            checkAndNotify()
        }
        return Unattended.SETTLED
    }

    /** Whether ending this process now would be noticed. */
    private fun inUse(): Boolean {
        val state = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
        return state.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND ||
            ZukuChat.state.value.working || ZukuAccess.busy || Zuku.running
    }

    /** Called by the new version when it is first there. */
    fun updated() {
        val version = getVersionName()
        val byUs = Version.parse(ShizukuSettings.getInstallingUpdate())
        ShizukuSettings.setInstallingUpdate("")
        File(appContext.cacheDir, FOLDER).deleteRecursively()
        UpdateNotifier.cancel(appContext)
        if (byUs != null && byUs == Version.parse(version)) {
            Diag.info(TAG, "updated to $version")
            UpdateNotifier.notifyUpdated(appContext, version)
        }
    }

    /**
     * [apk] as this copy can install it. A copy hidden under another package name needs the update
     * under that name as well, and with the label the user chose for it.
     */
    private fun fitted(apk: File): File {
        val pm = appContext.packageManager
        val name = pm.getPackageArchiveInfo(apk.path, 0)?.packageName ?: throw IOException("This is not an app.")
        if (app.packageName == name) return apk
        return apk.changePackageName(
            app.packageName,
            displayName = displayNameToKeep(
                currentLabel = app.applicationInfo.loadLabel(pm).toString(),
                appName = appContext.getString(R.string.app_name)
            )
        )
    }

    /**
     * Installs [apk] through the server, answering whether it did.
     *
     * The APK goes to `pm install` over stdin (`-S` takes the byte count), which is the one way to
     * hand it a file that leaves nothing behind: a copy in shared storage would be a second 36 MB
     * of the same APK sitting in the app's directory after every update. `-d` is there because a
     * downgrade is a legitimate update on a phone that has moved back to a release.
     *
     * `--user` keeps the install in the user this copy runs as. Without it `pm install` defaults
     * to all users, which adds a copy in every secondary profile on the phone - Dual Messenger or
     * Secure Folder on Samsung, for example - after every update (issue #398).
     *
     * False on any failure - no server, no permission, a refused install - and the caller falls
     * back to the session installer, which asks the user instead.
     */
    private suspend fun installWithShizuku(release: Release, apk: File): Boolean = withContext(Dispatchers.IO) {
        val process = newShellProcess(updateInstallCommand(apk.length(), UserHandleCompat.myUserId()))
            ?: return@withContext false

        // The new version looks for this, because this one is ended before it hears how it went.
        ShizukuSettings.setInstallingUpdate(release.version.toString())
        try {
            process.outputStream.use { out -> apk.inputStream().use { it.copyTo(out) } }
            val output = process.inputStream.bufferedReader().use { it.readText() }
            process.waitFor()

            val installed = output.contains("Success")
            if (!installed) {
                ShizukuSettings.setInstallingUpdate("")
                Diag.warn(
                    "UpdateHelper",
                    "the server did not install the update: ${output.trim().takeLast(300)}"
                )
            }
            installed
        } catch (e: Throwable) {
            Diag.warn("UpdateHelper", "the server could not install the update", e)
            ShizukuSettings.setInstallingUpdate("")
            false
        } finally {
            runCatching { process.destroy() }
        }
    }

    /**
     * How long a successful response is reused for. The home screen asks on every visit and
     * GitHub allows 60 unauthenticated requests an hour per address, so without this a
     * handful of tab switches is enough to earn a rate limit.
     */
    private const val CACHE_TTL_MS = 5 * 60 * 1000L

    private suspend fun fetchLatestRelease(useCache: Boolean = true): Release =
        withContext(Dispatchers.IO) {
            if (useCache && ::latestRelease.isInitialized &&
                System.currentTimeMillis() - fetchedAt < CACHE_TTL_MS
            ) {
                return@withContext latestRelease
            }

            try {
                requestLatestRelease().also {
                    latestRelease = it
                    fetchedAt = System.currentTimeMillis()
                }
            } catch (e: UpdateCheckException) {
                throw e
            } catch (e: IOException) {
                // No network, DNS failure, TLS trouble: the check never reached GitHub.
                throw UpdateCheckException(appContext.getString(R.string.update_check_offline), e)
            }
        }

    private fun requestLatestRelease(): Release {
        val url = "https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases?per_page=10"
        val request =
            Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .build()

        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()

            if (!response.isSuccessful) {
                // An exhausted rate limit comes back as 403 (or 429) with a JSON object
                // describing the limit rather than the release list, so the body cannot be
                // decoded as one. Say so instead of reporting a generic failure.
                if (response.code == 403 || response.code == 429) {
                    throw UpdateCheckException(rateLimitMessage(response))
                }
                throw UpdateCheckException(
                    appContext.getString(R.string.update_check_http_error, response.code)
                )
            }

            val releases =
                try {
                    json.decodeFromString<List<GitHubRelease>>(body)
                } catch (e: SerializationException) {
                    throw UpdateCheckException(
                        appContext.getString(R.string.update_check_failed), e
                    )
                }

            val filtered =
                if (ShizukuSettings.getUpdateMode() == ShizukuSettings.UpdateMode.BETA) {
                    releases
                } else {
                    releases.filter { !it.prerelease }
                }

            return filtered
                .mapNotNull { release ->
                    val version =
                        Version.parse(release.tag_name)
                            ?: return@mapNotNull null
                    // Each release carries the debug APK as well, and the API lists it
                    // first, so prefer the one that is not debug: it is the only one
                    // signed with the release key and able to install over this build.
                    val asset =
                        release.assets.firstOrNull {
                            it.name.endsWith(".apk") && !it.name.endsWith("-debug.apk")
                        } ?: release.assets.firstOrNull { it.name.endsWith(".apk") }
                            ?: return@mapNotNull null

                    Release(
                        version = version,
                        filename = asset.name,
                        url = asset.browser_download_url,
                        // Without it there is no telling whether what arrived is what was published.
                        digest = asset.digest ?: return@mapNotNull null,
                        notes = release.body
                    )
                }.maxByOrNull { it.version }
                ?: throw UpdateCheckException(
                    appContext.getString(R.string.update_check_no_release)
                )
        }
    }

    private fun rateLimitMessage(response: Response): String {
        val reset = response.header("X-RateLimit-Reset")?.toLongOrNull()
        if (reset != null) {
            val minutes = ((reset * 1000 - System.currentTimeMillis()) / 60_000L)
            if (minutes in 1L..120L) {
                return appContext.getString(R.string.update_check_rate_limited_minutes, minutes)
            }
        }
        return appContext.getString(R.string.update_check_rate_limited)
    }

    /** The APK of this release, checked against the hash GitHub has for it. Fetched once, however often it is needed. */
    private fun Release.download(): File {
        val folder = File(appContext.cacheDir, FOLDER).apply { mkdirs() }
        val apk = File(folder, "$version.apk")
        if (apk.isFile && "sha256:" + apk.sha256() == digest) return apk
        folder.listFiles()?.forEach { it.delete() }

        val hash = MessageDigest.getInstance("SHA-256")
        // Not through the cache, which would keep a second copy of it.
        val request = Request.Builder().url(url).cacheControl(CacheControl.Builder().noStore().build()).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("the server answered ${response.code}")
            val body = response.body ?: throw IOException("the server sent nothing")
            DigestOutputStream(apk.outputStream(), hash).use { body.byteStream().copyTo(it) }
        }
        if ("sha256:" + hash.digest().hex() != digest) {
            apk.delete()
            throw SecurityException("Digest of downloaded file does not match the one reported by GitHub")
        }
        return apk
    }

    private const val TAG = "UpdateHelper"
    private const val FOLDER = "updates"

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

    fun File.sha256(): String {
        val hash = MessageDigest.getInstance("SHA-256")
        inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                hash.update(buffer, 0, read)
            }
        }
        return hash.digest().hex()
    }

}
