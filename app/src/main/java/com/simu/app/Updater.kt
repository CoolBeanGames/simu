package com.simu.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

data class Release(val version: String, val url: String, val size: Long, val sha256: String?)

/** GitHub's "latest release" answer; null when it has no APK. */
fun parseRelease(text: String): Release? {
    val o = JSONObject(text)
    val assets = o.getJSONArray("assets")
    val apk = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.getString("name").endsWith(".apk") } ?: return null
    return Release(
        o.getString("tag_name").removePrefix("v"), apk.getString("browser_download_url"), apk.getLong("size"),
        apk.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:"),
    )
}

fun isNewer(a: String, b: String): Boolean {
    fun parts(v: String) = v.split('.').map { it.toIntOrNull() ?: 0 }
    val (x, y) = parts(a) to parts(b)
    for (n in 0 until maxOf(x.size, y.size)) x.getOrElse(n) { 0 }.compareTo(y.getOrElse(n) { 0 }).let { if (it != 0) return it > 0 }
    return false
}

/** ready: version downloaded, checked and waiting for a tap. message is only for the settings screen. */
data class UpdateState(val busy: Boolean = false, val ready: String? = null, val message: String? = null)

/** Finds, downloads and installs newer releases. Being offline is never an error. */
class Updater(private val ctx: Context, private val open: (String) -> InputStream) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val apk = File(ctx.cacheDir, "update.apk")
    /** The running install must not ask anything: Simu isn't on screen. */
    @Volatile var quiet = false
        private set

    /** Android lets an app update itself without asking from version 12, once it has installed itself before. */
    fun canInstallQuietly() = Build.VERSION.SDK_INT >= 31 && runCatching { ctx.packageManager.getInstallSourceInfo(ctx.packageName).installingPackageName == ctx.packageName }.getOrDefault(false)

    fun installQuietly() { if (_state.value.ready != null && canInstallQuietly()) install(quietly = true) }
    private var checked = 0L
    private val _state = MutableStateFlow(UpdateState())
    val state: StateFlow<UpdateState> = _state

    /** Checks at most every six hours unless the user asked. */
    fun check(asked: Boolean = false): Job? {
        if (!asked && checked != 0L && SystemClock.elapsedRealtime() - checked < 6 * 3_600_000) return null
        return scope.launch {
            if (!lock.tryLock()) return@launch
            try {
                _state.value = _state.value.copy(busy = true, message = null)
                _state.value = try {
                    find().also { checked = maxOf(1, SystemClock.elapsedRealtime()) }
                } catch (_: Exception) {
                    UpdateState(ready = _state.value.ready, message = "Couldn't check for updates. Try again when you're online.")
                }
            } finally {
                lock.unlock()
            }
        }
    }

    private fun find(): UpdateState {
        val r = parseRelease(open("https://api.github.com/repos/${BuildConfig.REPO}/releases/latest").bufferedReader().use { it.readText() })
        if (r == null || !isNewer(r.version, BuildConfig.VERSION_NAME)) {
            apk.delete()
            return UpdateState(message = "You have the newest build.")
        }
        if (!matches(r)) {
            open(r.url).use { i -> apk.outputStream().use { i.copyTo(it) } }
            if (!matches(r)) { apk.delete(); error("damaged download") }
        }
        return UpdateState(ready = r.version)
    }

    private fun matches(r: Release): Boolean {
        if (apk.length() != r.size) return false
        val sum = MessageDigest.getInstance("SHA-256").digest(apk.readBytes()).joinToString("") { "%02x".format(it) }
        return r.sha256 == null || r.sha256 == sum
    }

    /** Android itself refuses an APK that isn't signed with this app's key. */
    fun install(quietly: Boolean = false): Job = scope.launch {
        quiet = quietly
        try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            val installer = ctx.packageManager.packageInstaller
            installer.openSession(installer.createSession(params)).use { s ->
                s.openWrite("app", 0, apk.length()).use { o -> apk.inputStream().use { it.copyTo(o) }; s.fsync(o) }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                s.commit(PendingIntent.getBroadcast(ctx, 0, Intent(ctx, InstallReceiver::class.java), flags).intentSender)
            }
        } catch (e: Exception) {
            Log.w("Updater", e)
            failed("The update couldn't be installed. Tap Check now to try again.")
        }
    }

    fun failed(why: String) {
        checked = 0
        _state.value = UpdateState(message = why)
    }
}

/** Hears from Android how the install is going. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                if ((ctx.applicationContext as App).updater.quiet) {      // then it's offered the next time Simu is open
                    runCatching { ctx.packageManager.packageInstaller.abandonSession(i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)) }
                    return
                }
                @Suppress("DEPRECATION") val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                ctx.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> Unit   // aborted: the user said no, keep offering
            else -> {
                Log.w("Updater", "not installed: " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
                (ctx.applicationContext as App).updater.failed("Android didn't install the update. Tap Check now to try again.")
            }
        }
    }
}
