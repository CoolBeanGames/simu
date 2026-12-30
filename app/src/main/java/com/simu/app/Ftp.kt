package com.simu.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** A small FTP server for moving games from a PC. Passive mode only, one user, and nothing outside root can be reached. Not encrypted: for the home network. */
class FtpServer(private val root: File, private val user: String, private val password: String, private val address: InetAddress, port: Int) {
    private val server = ServerSocket(port, 20, address)
    private val clients: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    val port get() = server.localPort
    @Volatile private var closed = false
    @Volatile private var failures = 0

    fun start() = thread(name = "ftp", isDaemon = true) {
        while (!closed) {
            val s = try { server.accept() } catch (_: IOException) { break }
            if (clients.size >= 12) { s.close(); continue }
            clients += s
            thread(name = "ftp-client", isDaemon = true) {
                try { s.use { Session(it).run() } } catch (_: IOException) { } catch (e: Exception) { Log.w("Ftp", e) } finally { clients -= s }
            }
        }
    }

    fun stop() {
        closed = true
        runCatching { server.close() }
        clients.forEach { runCatching { it.close() } }
    }

    private inner class Session(private val s: Socket) {
        private val input = s.getInputStream().bufferedReader()
        private val out = s.getOutputStream()
        private var name = ""
        private var inside = false
        private var cwd = "/"
        private var data: ServerSocket? = null
        private var from: File? = null
        private var rest = 0L

        private fun say(line: String) { out.write("$line\r\n".encodeToByteArray()); out.flush() }

        /** The FTP path and its file; null when it would lead out of root. */
        private fun at(arg: String): Pair<String, File>? {
            val parts = ArrayList<String>()
            for (p in (if (arg.startsWith("/")) arg else "$cwd/$arg").split('/')) when (p) { "", "." -> Unit; ".." -> parts.removeLastOrNull(); else -> parts += p }
            val f = File(root, parts.joinToString("/"))
            val base = root.canonicalPath
            if (f.canonicalPath != base && !f.canonicalPath.startsWith(base + File.separator)) return null
            return "/" + parts.joinToString("/") to f
        }

        fun run() {
            s.soTimeout = 10 * 60_000
            say("220 Simu")
            try {
                while (true) {
                    val line = input.readLine() ?: return
                    val cmd = line.substringBefore(' ').uppercase()
                    val arg = line.substringAfter(' ', "")
                    if (!inside && cmd !in setOf("USER", "PASS", "QUIT", "FEAT", "SYST", "OPTS", "AUTH", "NOOP")) { say("530 Sign in first"); continue }
                    if (!handle(cmd, arg)) return
                }
            } finally {
                data?.close()
            }
        }

        private fun handle(cmd: String, arg: String): Boolean {
            when (cmd) {
                "USER" -> { name = arg; inside = false; say("331 Password, please") }
                "PASS" -> {
                    inside = name == user && MessageDigest.isEqual(arg.encodeToByteArray(), password.encodeToByteArray())
                    if (inside) { failures = 0; say("230 Welcome") } else { failures++; Thread.sleep(minOf(500L * failures, 5000)); say("530 Wrong user name or password") }
                }
                "QUIT" -> { say("221 Bye"); return false }
                "SYST" -> say("215 UNIX Type: L8")
                "FEAT" -> say("211-Features\r\n UTF8\r\n EPSV\r\n PASV\r\n SIZE\r\n MDTM\r\n REST STREAM\r\n MLST type*;size*;modify*;\r\n211 End")
                "OPTS" -> say("200 OK")
                "NOOP", "ALLO" -> say("200 OK")
                "TYPE", "MODE", "STRU" -> say("200 OK")
                "PWD", "XPWD" -> say("257 \"${cwd.replace("\"", "\"\"")}\"")
                "CWD", "XCWD" -> at(arg).let { if (it != null && it.second.isDirectory) { cwd = it.first; say("250 OK") } else say("550 No such folder") }
                "CDUP", "XCUP" -> { cwd = at("..")!!.first; say("250 OK") }
                "PASV" -> { val p = open(); val a = address.hostAddress!!.replace('.', ','); say("227 Entering Passive Mode ($a,${p / 256},${p % 256})") }
                "EPSV" -> say("229 Entering Extended Passive Mode (|||${open()}|)")
                "PORT", "EPRT" -> say("502 Use passive mode")
                "LIST", "NLST", "MLSD" -> {
                    val f = at(arg.split(' ').filter { !it.startsWith("-") }.joinToString(" "))?.second
                    if (f == null || !f.exists()) { data?.close(); data = null; say("550 No such folder") }
                    else transfer { c -> c.getOutputStream().buffered().use { o -> (if (f.isDirectory) f.listFiles().orEmpty().sortedBy { it.name.lowercase() } else listOf(f)).forEach { o.write("${row(cmd, it)}\r\n".encodeToByteArray()) } } }
                }
                "MLST" -> at(arg)?.second?.takeIf { it.exists() }.let { if (it == null) say("550 No such file") else say("250-Listing\r\n ${row("MLSD", it)}\r\n250 End") }
                "SIZE" -> file(arg) { say("213 ${it.length()}") }
                "MDTM" -> file(arg) { say("213 ${STAMP.format(Instant.ofEpochMilli(it.lastModified()))}") }
                "REST" -> { rest = arg.toLongOrNull()?.coerceAtLeast(0) ?: 0; say("350 OK") }
                "RETR" -> file(arg) { f -> val skip = rest; rest = 0; transfer { c -> f.inputStream().use { i -> i.channel.position(skip); c.getOutputStream().use { i.copyTo(it, 256 * 1024) } } } }
                "STOR", "APPE" -> {
                    val f = at(arg)?.second
                    val skip = rest; rest = 0
                    if (f == null || f.isDirectory || f.parentFile?.isDirectory != true) { data?.close(); data = null; say("553 Can't save there") }
                    else transfer { c -> RandomAccessFile(f, "rw").use { r ->
                        val start = if (cmd == "APPE") r.length() else skip
                        r.setLength(minOf(start, r.length())); r.seek(start)
                        val buf = ByteArray(256 * 1024)
                        c.getInputStream().use { i -> while (true) { val n = i.read(buf); if (n < 0) break; r.write(buf, 0, n) } }
                    } }
                }
                "DELE" -> file(arg) { say(if (it.delete()) "250 Deleted" else "550 Can't delete it") }
                "RMD", "XRMD" -> at(arg).let { say(if (it != null && it.first != "/" && it.second.isDirectory && it.second.delete()) "250 Deleted" else "550 Can't delete it. Is it empty?") }
                "MKD", "XMKD" -> at(arg).let { say(if (it != null && it.second.mkdir()) "257 \"${it.first}\"" else "550 Can't make it") }
                "RNFR" -> { from = at(arg)?.takeIf { it.first != "/" }?.second?.takeIf { it.exists() }; say(if (from != null) "350 To what?" else "550 No such file") }
                "RNTO" -> { val to = at(arg)?.second; val f = from; from = null; say(if (f != null && to != null && !to.exists() && f.renameTo(to)) "250 Renamed" else "553 Can't rename it") }
                else -> say("502 Not supported")
            }
            return true
        }

        private fun file(arg: String, op: (File) -> Unit) { val f = at(arg)?.second; if (f != null && f.isFile) op(f) else { data?.close(); data = null; say("550 No such file") } }

        private fun open(): Int { data?.close(); return ServerSocket(0, 1, address).also { it.soTimeout = 30_000; data = it }.localPort }

        private fun transfer(op: (Socket) -> Unit) {
            val d = data ?: return say("425 Use PASV first")
            data = null
            say("150 Here it comes")
            val ok = try {
                d.use { it.accept() }.use { c -> if (c.inetAddress != s.inetAddress) throw IOException("someone else connected"); op(c) }
                true
            } catch (e: IOException) {
                Log.w("Ftp", e); false
            }
            say(if (ok) "226 Done" else "426 Transfer stopped")
        }

        private fun row(cmd: String, f: File): String {
            val t = Instant.ofEpochMilli(f.lastModified())
            return when (cmd) {
                "NLST" -> f.name
                "MLSD" -> "type=${if (f.isDirectory) "dir" else "file"};${if (f.isFile) "size=${f.length()};" else ""}modify=${STAMP.format(t)}; ${f.name}"
                else -> "${if (f.isDirectory) "drwxr-xr-x" else "-rw-r--r--"} 1 simu simu ${f.length()} ${(if (System.currentTimeMillis() - f.lastModified() > 180L * 24 * 3600 * 1000) OLD else NEW).format(t)} ${f.name}"
            }
        }
    }

    private companion object {
        val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC)
        val NEW: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM dd HH:mm", Locale.US).withZone(ZoneOffset.UTC)
        val OLD: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM dd  yyyy", Locale.US).withZone(ZoneOffset.UTC)
    }
}

/** Keeps the server going while other apps are open. address is null when it's off. */
class FtpService : Service() {
    private var server: FtpServer? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        val app = application as App
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("ftp", "File transfer", NotificationManager.IMPORTANCE_LOW))
        val ip = lanAddress(this)
        val text = if (ip == null) "Starting" else "ftp://${ip.hostAddress}:$PORT"
        val stop = PendingIntent.getService(this, 1, Intent(this, FtpService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        startForeground(1, Notification.Builder(this, "ftp").setSmallIcon(R.drawable.ic_fg).setContentTitle("File transfer is on").setContentText(text).setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .addAction(Notification.Action.Builder(null, "Stop", stop).build()).build())
        if (i?.action == "stop") { stopSelf(); return START_NOT_STICKY }
        if (server != null) return START_NOT_STICKY
        val root = app.store.root
        error.value = null
        if (ip == null || root == null) {
            error.value = if (root == null) "Choose your games folder first." else "Connect to Wi-Fi first."
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            server = FtpServer(root, USER, password(app.store), ip, PORT).also { it.start() }
            address.value = text
            wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "simu:ftp").apply { acquire(6 * 3_600_000L) }
        } catch (e: IOException) {
            Log.w("Ftp", e)
            error.value = "File transfer couldn't start. Is another FTP app using port $PORT?"
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Android 15 ends this kind of service after 6 hours. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        server?.let { it.stop(); (application as App).store.rescan { (application as App).art.fetchMissing() } }
        server = null
        wake?.takeIf { it.isHeld }?.release()
        address.value = null
    }

    companion object {
        const val PORT = 2121
        const val USER = "simu"
        val address = MutableStateFlow<String?>(null)
        val error = MutableStateFlow<String?>(null)

        fun password(store: Store) = store.secrets["ftp.password"].ifEmpty { newPassword(store) }
        fun newPassword(store: Store): String {
            val r = java.security.SecureRandom()
            return String(CharArray(8) { "abcdefghjkmnpqrstuvwxyz23456789".let { a -> a[r.nextInt(a.length)] } }).also { store.secrets["ftp.password"] = it }
        }
        fun start(ctx: Context) { ctx.startForegroundService(Intent(ctx, FtpService::class.java)) }
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, FtpService::class.java)) }

        /** This device's address at home: Wi-Fi or cable, never mobile data. */
        fun lanAddress(ctx: Context): InetAddress? {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            @Suppress("DEPRECATION") return cm.allNetworks.filter { n -> cm.getNetworkCapabilities(n)?.let { (it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) && !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) } == true }
                .firstNotNullOfOrNull { n -> cm.getLinkProperties(n)?.linkAddresses?.map { it.address }?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress } }
        }
    }
}
