package com.simu.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.Log

/**
 * The checksum RetroAchievements knows a disc by, worked out by the same code of RetroArch that does it when the game starts (native/retroarch/simu.c),
 * so Simu can tell beforehand what will happen. That code lives in a process of its own: a broken file may crash it, but not Simu.
 */
object Checksums {
    /** Only in that process. */
    external fun of(path: ByteArray, console: Int): String?

    const val PROCESS = ":checks"
    private const val SUM = "sum"

    /** Blank when the file has none, null when it couldn't be asked. */
    fun ask(ctx: Context, path: String, console: Int): String? = try {
        // Unstable: with the other kind Android would end Simu along with that process.
        ctx.contentResolver.acquireUnstableContentProviderClient("${ctx.packageName}.checks")?.use { c -> c.call(SUM, path, Bundle().apply { putInt("console", console) })?.getString(SUM) }
    } catch (_: android.os.DeadObjectException) { "" } catch (e: Exception) { Log.w("Checksums", e); null }

    class Provider : ContentProvider() {
        private val ready by lazy { runCatching { System.loadLibrary("retroarch-activity") }.onFailure { Log.w("Checksums", it) }.isSuccess }
        override fun onCreate() = true
        @Synchronized override fun call(method: String, arg: String?, extras: Bundle?): Bundle? =
            if (method != SUM || arg == null || !ready) null else Bundle().apply { putString(SUM, of(arg.encodeToByteArray(), extras!!.getInt("console")).orEmpty().lowercase()) }
        override fun query(uri: Uri, columns: Array<String>?, selection: String?, args: Array<String>?, order: String?) = null
        override fun getType(uri: Uri) = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    }
}
