package com.simu.app

import android.app.Activity
import android.content.Context
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** One file in the shared "Simu Saves" folder. path: "retroarch-saves/Zelda.srm". */
data class RemoteFile(val id: String, val path: String, val md5: String, val modified: Long)

/** What sync needs from Google Drive; tests use a pretend one. */
interface SaveCloud {
    fun list(): List<RemoteFile>
    fun download(f: RemoteFile): ByteArray
    fun upload(path: String, data: ByteArray, modified: Long, replaces: RemoteFile?): RemoteFile
}

data class SyncResult(val up: Int = 0, val down: Int = 0, val conflicts: Int = 0, val skipped: Int = 0)

fun md5(b: ByteArray) = MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it) }

/**
 * Two-way sync of the emulators' save folders. last = the checksum both sides had after the previous sync, by path.
 * Nothing is ever deleted on either side, and a local file is copied to backups before it is replaced.
 */
class SaveSync(private val folders: Map<String, File>, private val backups: File, private val cloud: SaveCloud, private val last: MutableMap<String, String>, private val stamp: String) {
    fun run(): SyncResult {
        var r = SyncResult()
        val remote = cloud.list().groupBy { it.path }.mapValues { (_, l) -> l.maxBy { it.modified } }
        val local = HashMap<String, File>()
        for ((name, dir) in folders) if (dir.isDirectory) dir.walkTopDown().maxDepth(6).filter { it.isFile && !it.name.startsWith(".") }.forEach { local["$name/${it.relativeTo(dir).invariantSeparatorsPath}"] = it }
        for (path in (remote.keys + local.keys).sorted()) {
            val there = remote[path]
            val here = local[path]
            if (here != null && here.length() > MAX) { r = r.copy(skipped = r.skipped + 1); continue }
            val data = here?.readBytes()
            val sum = data?.let(::md5)
            if (sum != null && there != null && sum == there.md5) { last[path] = sum; continue }
            val changedHere = sum != null && sum != last[path]
            val changedThere = there != null && there.md5 != last[path]
            when {
                here == null -> { if (get(path, there!!, null)) r = r.copy(down = r.down + 1) }
                there == null || (changedHere && !changedThere) -> { put(path, here, data!!, sum!!, there); r = r.copy(up = r.up + 1) }
                changedThere && !changedHere -> { if (get(path, there, data)) r = r.copy(down = r.down + 1) }
                else -> {       // played on two devices without syncing in between: the later save counts, the other one is kept in backups
                    r = r.copy(conflicts = r.conflicts + 1)
                    if (here.lastModified() >= there.modified) {
                        backup("$path.other", cloud.download(there))
                        put(path, here, data!!, sum!!, there); r = r.copy(up = r.up + 1)
                    } else if (get(path, there, data)) r = r.copy(down = r.down + 1)
                }
            }
        }
        return r
    }

    private fun put(path: String, f: File, data: ByteArray, sum: String, replaces: RemoteFile?) {
        cloud.upload(path, data, f.lastModified(), replaces)
        last[path] = sum
    }

    private fun get(path: String, f: RemoteFile, old: ByteArray?): Boolean {
        val dir = folders[path.substringBefore('/')] ?: return false       // a folder this device doesn't sync
        val to = File(dir, path.substringAfter('/'))
        if (!to.canonicalPath.startsWith(dir.canonicalPath + File.separator)) return false
        val data = cloud.download(f)
        if (md5(data) != f.md5) throw IOException("damaged download")
        if (old != null) backup(path, old)
        to.parentFile!!.mkdirs()
        val tmp = File(to.parentFile, ".simu-${to.name}")
        tmp.writeBytes(data)
        try { tmp.replace(to) } finally { tmp.delete() }
        to.setLastModified(f.modified)
        last[path] = f.md5
        return true
    }

    private fun backup(path: String, data: ByteArray) = File(backups, "$stamp/$path").run { parentFile!!.mkdirs(); writeBytes(data) }

    companion object { const val MAX = 128L * 1024 * 1024 }
}

data class DriveState(val busy: Boolean = false, val message: String? = null, val at: Long = 0)

/** Optional: keeps saves in a "Simu Saves" folder in the person's own Google Drive. Simu can only see files it put there itself. */
class DriveSync(private val ctx: Context, private val store: Store, private val http: Http) {
    private val lock = Mutex()
    private val _state = MutableStateFlow(DriveState(at = store.settings["drive.at"].toLongOrNull() ?: 0))
    val state: StateFlow<DriveState> = _state
    /** It needs Google's Cloud Console, which Simu doesn't use. Only where it has worked before is it still shown and run; for all others there is the backup (SaveBackup). */
    val works get() = (store.settings["drive.at"].toLongOrNull() ?: 0) > 0
    val on get() = works && store.settings.on("drive")
    private val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/drive.file"))).build()

    fun folders(): Map<String, File> = FOLDERS.associate { f -> f.id to File(store.settings["save.${f.id}"].ifEmpty { f.path }) }.filterKeys { store.settings.on("sync.$it", FOLDERS.first { f -> f.id == it }.default) }

    /** Asks for permission if it is needed; the answer comes back through ask. */
    fun turnOn(activity: Activity, ask: ActivityResultLauncher<IntentSenderRequest>) {
        Identity.getAuthorizationClient(activity).authorize(request).addOnSuccessListener { r ->
            val p = r.pendingIntent
            if (r.hasResolution() && p != null) ask.launch(IntentSenderRequest.Builder(p.intentSender).build()) else granted()
        }.addOnFailureListener { Log.w("Drive", it); _state.value = DriveState(message = "Google didn't answer. Is Google Play services on this device, and are you online?") }
    }

    fun granted() { store.settings["drive"] = "1"; store.scope.launch { sync() } }
    fun refused() { _state.value = DriveState(message = "Google Drive wasn't connected.") }
    fun turnOff() { store.settings["drive"] = ""; _state.value = DriveState() }

    suspend fun sync() {
        if (!on || !hasFiles(ctx) || !lock.tryLock()) return
        val file = android.util.AtomicFile(File(ctx.filesDir, "drive-sync.json"))
        val last = HashMap(file.text()?.let { runCatching { JSONObject(it).strings() }.getOrNull() }.orEmpty())
        try {
            _state.value = _state.value.copy(busy = true, message = null)
            val auth = Tasks.await(Identity.getAuthorizationClient(ctx).authorize(request))
            val token = auth.accessToken.takeIf { !auth.hasResolution() } ?: return fail("Google Drive needs your permission again. Turn it off and on.")
            val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm-ss"))
            val r = SaveSync(folders(), File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "save-backups"), GoogleDrive(http, token), last, stamp).run()
            val now = System.currentTimeMillis()
            store.settings["drive.at"] = now.toString()
            _state.value = DriveState(at = now, message = listOfNotNull(
                "${r.up} sent, ${r.down} received",
                if (r.conflicts > 0) "${r.conflicts} played on two devices: the newer save was kept, the other is in backups" else null,
                if (r.skipped > 0) "${r.skipped} too big" else null,
            ).joinToString(". "))
        } catch (e: HttpError) {
            Log.w("Drive", e.body)
            fail(if ("accessNotConfigured" in e.body || "SERVICE_DISABLED" in e.body) "Google Drive isn't switched on for Simu yet." else if ("storageQuota" in e.body) "Your Google Drive is full." else "Google Drive has a problem right now (${e.status}). It's tried again later.")
        } catch (e: Exception) {
            Log.w("Drive", e)
            fail("Couldn't sync your saves. It's tried again later.")
        } finally {
            // Also after an error: what did get through must be remembered, or it would look like a conflict next time.
            runCatching { file.save(JSONObject(last as Map<*, *>).toString()) }
            lock.unlock()
        }
    }

    private fun fail(why: String) { _state.value = _state.value.copy(busy = false, message = why) }

    class Folder(val id: String, val title: String, val path: String, val default: Boolean = true)

    companion object {
        val FOLDERS = listOf(
            Folder("retroarch-saves", "RetroArch saves", "/storage/emulated/0/RetroArch/saves"),
            Folder("retroarch-states", "RetroArch save states", "/storage/emulated/0/RetroArch/states", false),
            Folder("ps2-cards", "PS2 memory cards", "/storage/emulated/0/RetroArch/system/pcsx2/memcards"),
            Folder("ppsspp-saves", "PPSSPP saves", "/storage/emulated/0/PSP/SAVEDATA"),
            Folder("ppsspp-states", "PPSSPP save states", "/storage/emulated/0/PSP/PPSSPP_STATE", false),
        )
    }
}

/** Drive's REST API. Files are flat in one folder; their path is in appProperties, which other apps don't see. */
class GoogleDrive(private val http: Http, token: String) : SaveCloud {
    private val auth = mapOf("Authorization" to "Bearer $token")
    private val folder by lazy { find("name='$FOLDER' and mimeType='$DIR' and trashed=false").firstOrNull()?.getString("id") ?: json("POST", "$API/files?fields=id", JSONObject().put("name", FOLDER).put("mimeType", DIR)).getString("id") }

    private fun json(method: String, url: String, body: JSONObject) = JSONObject(http.text(url, auth + ("Content-Type" to "application/json; charset=UTF-8"), method, body.toString().encodeToByteArray()))

    private fun find(q: String): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        var page = ""
        do {
            val r = JSONObject(http.text("$API/files?pageSize=1000&q=${enc(q)}&fields=${enc("nextPageToken,files(id,name,md5Checksum,modifiedTime,appProperties)")}" + if (page.isEmpty()) "" else "&pageToken=${enc(page)}", auth))
            out += r.getJSONArray("files").objects()
            page = r.optString("nextPageToken")
        } while (page.isNotEmpty())
        return out
    }

    override fun list() = find("'$folder' in parents and trashed=false").mapNotNull(::remote)

    /** A property holds at most 124 bytes with its name, so long paths are split. */
    private fun remote(o: JSONObject): RemoteFile? {
        val p = o.optJSONObject("appProperties") ?: return null
        val path = generateSequence(0) { it + 1 }.map { p.optString("p$it") }.takeWhile { it.isNotEmpty() }.joinToString("")
        if (path.isEmpty() || !o.has("md5Checksum")) return null
        return RemoteFile(o.getString("id"), java.net.URLDecoder.decode(path, "UTF-8"), o.getString("md5Checksum"), Instant.parse(o.getString("modifiedTime")).toEpochMilli())
    }

    override fun download(f: RemoteFile) = http.bytes("$API/files/${f.id}?alt=media", auth)

    override fun upload(path: String, data: ByteArray, modified: Long, replaces: RemoteFile?): RemoteFile {
        val meta = JSONObject().put("name", path.replace('/', ' ')).put("modifiedTime", Instant.ofEpochMilli(modified).toString())
            .put("appProperties", JSONObject().also { o -> enc(path).chunked(100).forEachIndexed { n, s -> o.put("p$n", s) } })
        if (replaces == null) meta.put("parents", JSONArray().put(folder))
        val edge = "simu-${md5(data)}"
        val body = "--$edge\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n--$edge\r\nContent-Type: application/octet-stream\r\n\r\n".encodeToByteArray() + data + "\r\n--$edge--".encodeToByteArray()
        val url = "https://www.googleapis.com/upload/drive/v3/files${replaces?.let { "/" + it.id }.orEmpty()}?uploadType=multipart&fields=id"
        val id = JSONObject(http.text(url, auth + ("Content-Type" to "multipart/related; boundary=$edge"), if (replaces == null) "POST" else "PATCH", body)).getString("id")
        return RemoteFile(id, path, md5(data), modified)
    }

    private companion object {
        const val API = "https://www.googleapis.com/drive/v3"
        const val DIR = "application/vnd.google-apps.folder"
        const val FOLDER = "Simu Saves"
    }
}
