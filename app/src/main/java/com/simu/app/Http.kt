package com.simu.app

import java.io.IOException
import java.io.InputStream
import java.net.HttpRetryException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class HttpError(val status: Int, val body: String) : IOException("HTTP $status")

fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

/** A file name for any id. */
fun sha1(s: String) = java.security.MessageDigest.getInstance("SHA-1").digest(s.encodeToByteArray()).joinToString("") { "%02x".format(it) }

/** Plain HTTPS requests. Errors never contain the address: it can hold a key. */
open class Http(private val connect: Int = 15_000, private val read: Int = 60_000) {
    open fun open(url: String): InputStream = request(url).inputStream

    open fun bytes(url: String, headers: Map<String, String> = emptyMap(), method: String = "GET", body: ByteArray? = null): ByteArray {
        val c = request(url, headers, method, body)
        try { return c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
    }

    fun text(url: String, headers: Map<String, String> = emptyMap(), method: String = "GET", body: ByteArray? = null) = bytes(url, headers, method, body).decodeToString()

    private fun request(url: String, headers: Map<String, String> = emptyMap(), method: String = "GET", body: ByteArray? = null): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = connect
        c.readTimeout = read
        // HttpURLConnection has no PATCH; Google accepts it as an override.
        if (method == "PATCH") { c.requestMethod = "POST"; c.setRequestProperty("X-HTTP-Method-Override", "PATCH") } else c.requestMethod = method
        c.setRequestProperty("User-Agent", "Simu/${BuildConfig.VERSION_NAME}")
        headers.forEach(c::setRequestProperty)
        if (body != null) { c.doOutput = true; c.setFixedLengthStreamingMode(body.size); c.outputStream.use { it.write(body) } }
        // A 401 after a body that was sent without a copy of it comes as this exception.
        val status = try { c.responseCode } catch (e: HttpRetryException) { c.disconnect(); throw HttpError(e.responseCode(), "") } catch (e: IOException) { c.disconnect(); throw IOException("no connection", null) }
        if (status !in 200..299) {
            val text = c.errorStream?.use { it.readBytes().decodeToString() }.orEmpty()
            c.disconnect()
            throw HttpError(status, text.take(2000))
        }
        return c
    }
}
