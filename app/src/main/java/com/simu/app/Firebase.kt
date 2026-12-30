package com.simu.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant

/** The server said no: 403 is the rules refusing. */
class CloudError(val status: Int, val reason: String) : IOException("$reason ($status)")

/** A sign-in to one project. refresh lasts; token is good for an hour. */
data class Session(val uid: String, val refresh: String, val token: String = "", val until: Long = 0, val email: String = "")

/** One document, with its fields as plain JSON. */
class Doc(val fields: JSONObject, val updated: String)

/** One Firebase project over REST: sign-in and the few Firestore calls the app needs. emulator is for tests. */
class Firebase(val project: String, private val apiKey: String, emulator: Boolean = false) {
    private val auth = if (emulator) "http://127.0.0.1:9099/" else "https://"
    private val store = (if (emulator) "http://127.0.0.1:8080" else "https://firestore.googleapis.com") + "/v1/"
    private val root = "projects/$project/databases/(default)/documents"

    fun signInWithGoogle(idToken: String): Session = signIn(
        "signInWithIdp",
        JSONObject().put("postBody", "id_token=${enc(idToken)}&providerId=google.com").put("requestUri", "http://localhost").put("returnIdpCredential", true),
    )

    fun signInAnonymously(): Session = signIn("signUp", JSONObject())

    private fun signIn(method: String, body: JSONObject): Session {
        val r = JSONObject(http("${auth}identitytoolkit.googleapis.com/v1/accounts:$method?key=$apiKey", null, body.put("returnSecureToken", true).toString()))
        return Session(r.getString("localId"), r.getString("refreshToken"), r.getString("idToken"), until(r.optString("expiresIn")), r.optString("email"))
    }

    /** The same sign-in with a token that still works. */
    fun fresh(s: Session): Session {
        if (s.token.isNotEmpty() && System.currentTimeMillis() < s.until) return s
        val r = JSONObject(http("${auth}securetoken.googleapis.com/v1/token?key=$apiKey", null, "grant_type=refresh_token&refresh_token=${enc(s.refresh)}", form = true))
        return s.copy(refresh = r.getString("refresh_token"), token = r.getString("id_token"), until = until(r.optString("expires_in")))
    }

    private fun until(seconds: String) = System.currentTimeMillis() + (seconds.toLongOrNull() ?: 3600) * 1000 - 120_000

    /** Null when it doesn't exist. */
    fun get(s: Session, path: String): Doc? = try {
        val d = JSONObject(http("$store$root/$path", s.token, null))
        Doc(plain(JSONObject().put("mapValue", d)) as JSONObject, d.getString("updateTime"))
    } catch (e: CloudError) {
        if (e.status == 404) null else throw e
    }

    /**
     * Writes only the named fields (dotted for one inside a map); others in the document stay.
     * times: fields the server fills with its own time. union: list field to (values to add).
     * expect: refuse unless the document was last changed then; "" = unless it doesn't exist yet.
     */
    fun merge(s: Session, path: String, fields: JSONObject, mask: List<String>, times: List<String> = emptyList(), union: Pair<String, String>? = null, expect: String? = null) {
        val transforms = JSONArray()
        times.forEach { transforms.put(JSONObject().put("fieldPath", it).put("setToServerValue", "REQUEST_TIME")) }
        union?.let { (f, v) -> transforms.put(JSONObject().put("fieldPath", f).put("appendMissingElements", JSONObject().put("values", JSONArray().put(typed(v))))) }
        val write = JSONObject()
            .put("update", JSONObject().put("name", "$root/$path").put("fields", typed(fields).getJSONObject("mapValue").getJSONObject("fields")))
            .put("updateMask", JSONObject().put("fieldPaths", JSONArray(mask)))
        if (transforms.length() > 0) write.put("updateTransforms", transforms)
        if (expect != null) write.put("currentDocument", if (expect.isEmpty()) JSONObject().put("exists", false) else JSONObject().put("updateTime", expect))
        http("$store$root:commit", s.token, JSONObject().put("writes", JSONArray().put(write)).toString())
    }

    private fun http(url: String, token: String?, body: String?, form: Boolean = false): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            if (token != null) c.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", if (form) "application/x-www-form-urlencoded" else "application/json")
                c.outputStream.use { it.write(body.encodeToByteArray()) }
            }
            if (c.responseCode in 200..299) return c.inputStream.bufferedReader().use { it.readText() }
            val text = c.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            throw CloudError(c.responseCode, runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrDefault("server error"))
        } finally {
            c.disconnect()
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}

/** Firestore's typed value to plain JSON; times become milliseconds. */
private fun plain(v: JSONObject): Any = when (val k = v.keys().asSequence().first { it.endsWith("Value") }) {
    "integerValue" -> v.getString(k).toLong()
    "timestampValue" -> Instant.parse(v.getString(k)).toEpochMilli()
    "mapValue" -> JSONObject().also { o -> v.getJSONObject(k).optJSONObject("fields")?.let { f -> f.keys().forEach { o.put(it, plain(f.getJSONObject(it))) } } }
    "arrayValue" -> JSONArray().also { a -> v.getJSONObject(k).optJSONArray("values")?.let { x -> for (n in 0 until x.length()) a.put(plain(x.getJSONObject(n))) } }
    else -> v.get(k)
}

private fun typed(v: Any): JSONObject = when (v) {
    is Int, is Long -> JSONObject().put("integerValue", v.toString())
    is JSONObject -> JSONObject().put("mapValue", JSONObject().put("fields", JSONObject().also { f -> v.keys().forEach { f.put(it, typed(v.get(it))) } }))
    else -> JSONObject().put("stringValue", v as String)
}
