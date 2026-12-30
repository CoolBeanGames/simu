package com.simu.app

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class AndroidApp(val pkg: String, val activity: String, val label: String, val isGame: Boolean) {
    val id get() = "android/$pkg"
}

/** What launching came to: null worked, otherwise what to tell the person. */
class Emulators(private val ctx: Context, private val store: Store) {
    private val pm = ctx.packageManager
    /** Core names RetroArch says it has; null until it answers (versions before 1.22 or so never do). */
    private val _cores = MutableStateFlow<Set<String>?>(null)
    val cores: StateFlow<Set<String>?> = _cores
    private val _apps = MutableStateFlow<List<AndroidApp>>(emptyList())
    val apps: StateFlow<List<AndroidApp>> = _apps

    private fun installed(pkg: String) = runCatching { pm.getApplicationInfo(pkg, 0).enabled }.getOrDefault(false)
    val retroArch: String? get() = store.settings["retroarch"].takeIf { it.isNotEmpty() && installed(it) } ?: RETROARCH.firstOrNull(::installed)
    val ppsspp: String? get() = PPSSPP.firstOrNull(::installed)

    init {
        ContextCompat.registerReceiver(ctx, object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                // Any app can send this, so it only ever picks among names Simu already knows.
                val known = Systems.all.flatMap { it.cores }.toSet()
                _cores.value = i.getStringArrayExtra("CORES").orEmpty().map { it.substringBefore("_libretro") }.filter { it in known }.toSet()
            }
        }, IntentFilter("com.retroarch.INSTALLED_CORES_RESULT"), ContextCompat.RECEIVER_EXPORTED)
    }

    fun refresh() {
        retroArch?.let { ctx.sendBroadcast(Intent("com.retroarch.QUERY_INSTALLED_CORES").setClassName(it, "com.retroarch.browser.receiver.InstalledCoresReceiver")) }
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        _apps.value = pm.queryIntentActivities(i, 0).map { it.activityInfo }.filter { it.packageName != ctx.packageName }.distinctBy { it.packageName }.map { a ->
            @Suppress("DEPRECATION") val game = a.applicationInfo.category == ApplicationInfo.CATEGORY_GAME || a.applicationInfo.flags and ApplicationInfo.FLAG_IS_GAME != 0
            AndroidApp(a.packageName, a.name, a.loadLabel(pm).toString(), game)
        }.sortedBy { it.label.lowercase() }
    }

    fun icon(pkg: String): Drawable? = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()

    /** "ppsspp-app" or a core name: chosen for the game, else for the system, else the best one installed. */
    fun chosen(g: Game): String = store.settings["core:${g.id}"].ifEmpty { chosen(Systems[g.system]!!) }
    fun chosen(s: GameSystem): String = store.settings["core:${s.id}"].ifEmpty {
        if (s.id == "psp" && (ppsspp != null || retroArch == null)) PPSSPP_APP
        else s.cores.firstOrNull { it in _cores.value.orEmpty() } ?: s.cores.first()
    }
    fun options(s: GameSystem) = (if (s.id == "psp") listOf(PPSSPP_APP) else emptyList()) + s.cores

    fun intent(g: Game): Result<Intent> = runCatching {
        if (!g.file.exists()) error("This file isn't there any more. Rescan your games in Settings.")
        val with = chosen(g)
        if (with == PPSSPP_APP) {
            val pkg = ppsspp ?: error("PPSSPP isn't installed. Get it from ppsspp.org or Google Play.")
            val uri = GameProvider.uri(ctx, g)
            Intent(Intent.ACTION_VIEW).setClassName(pkg, "org.ppsspp.ppsspp.PpssppActivity").setDataAndType(uri, "application/octet-stream").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else {
            val pkg = retroArch ?: error("RetroArch isn't installed. Get it from retroarch.com.")
            _cores.value?.let { if (with !in it) error("RetroArch doesn't have the core “$with” yet. In RetroArch: Main Menu › Load Core › Download a Core.") }
            Intent(Intent.ACTION_MAIN).setClassName(pkg, "com.retroarch.browser.retroactivity.RetroActivityFuture")
                .putExtra("ROM", g.path)
                .putExtra("LIBRETRO", "/data/data/$pkg/cores/${with}_libretro_android.so")
                .putExtra("CONFIGFILE", "/storage/emulated/0/Android/data/$pkg/files/retroarch.cfg")
        }
    }.map { it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK) }

    fun launch(from: Context, g: Game): String? {
        val i = intent(g).getOrElse { return it.message }
        return start(from, i, g.id)
    }

    fun launch(from: Context, a: AndroidApp): String? =
        start(from, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(ComponentName(a.pkg, a.activity)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED), a.id.takeIf { a.isGame })

    private fun start(from: Context, i: Intent, id: String?): String? = try {
        from.startActivity(i)
        if (id != null) {
            store.settings["session"] = "${System.currentTimeMillis()} $id"
            store.change { it.played(store.device, id, 0, System.currentTimeMillis(), started = true) }
        }
        null
    } catch (_: Exception) {
        "Android couldn't open it."
    }

    /** Counts the time since the last launch. An estimate: Android doesn't say when the game was closed, so one sitting counts for at most 4 hours. */
    fun ended(now: Long = System.currentTimeMillis()): Boolean {
        val s = store.settings["session"].ifEmpty { return false }
        store.settings["session"] = ""
        val seconds = ((now - (s.substringBefore(' ').toLongOrNull() ?: now)) / 1000).coerceIn(0, 4 * 3600)
        if (seconds >= 30) store.change { it.played(store.device, s.substringAfter(' '), seconds, now, started = false) }
        return true
    }

    fun openInfo(from: Context, pkg: String) {
        runCatching { from.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    companion object {
        const val PPSSPP_APP = "ppsspp-app"
        val RETROARCH = listOf("com.retroarch.aarch64", "com.retroarch", "com.retroarch.ra32")
        val PPSSPP = listOf("org.ppsspp.ppssppgold", "org.ppsspp.ppsspp")
    }
}

fun coreName(id: String) = if (id == Emulators.PPSSPP_APP) "PPSSPP (standalone)" else id.replace('_', ' ')
