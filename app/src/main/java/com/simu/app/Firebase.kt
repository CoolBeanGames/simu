package com.simu.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant

/** The server said no: 403 is the rules refusing. code: its word for it, such as ABORTED. */
class CloudError(val status: Int, val reason: String, val code: String = "") : IOException("$reason ($status)")

/** A sign-in to one project. refresh lasts; token is good for an hour. */
data class Session(val uid: String, val refresh: String, val token: String = "", val until: Long = 0, val email: String = "")

/** One document, with its fields as plain JSON. */
class Doc(val fields: JSONObject, val updated: String, val id: String = "")

/** One Firebase project over REST: sign-in and the few Firestore calls the app needs. emulator and port (of its database) are for tests. */
class Firebase(val project: String, private val apiKey: String, emulator: Boolean = false, port: Int = 8080) {
    private val auth = if (emulator) "http://127.0.0.1:9099/" else "https://"
    private val store = (if (emulator) "http://127.0.0.1:$port" else "https://firestore.googleapis.com") + "/v1/"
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

    private fun doc(d: JSONObject) = Doc(plain(JSONObject().put("mapValue", d)) as JSONObject, d.getString("updateTime"), d.getString("name").substringAfterLast('/'))
    private fun mask(fields: List<String>) = JSONObject().put("fieldPaths", JSONArray(fields))

    /** Null when it doesn't exist. Without a session only what everyone may read. fields: only these, to leave out big ones. */
    fun get(s: Session?, path: String, fields: List<String> = emptyList()): Doc? = try {
        doc(JSONObject(http("$store$root/$path" + fields.joinToString("&", if (fields.isEmpty()) "" else "?") { "mask.fieldPaths=${enc(it)}" }, s?.token, null)))
    } catch (e: CloudError) {
        if (e.status == 404) null else throw e
    }

    /** Several at once, by their path. Those that don't exist are left out. */
    fun getAll(s: Session?, paths: List<String>, fields: List<String> = emptyList()): Map<String, Doc> {
        if (paths.isEmpty()) return emptyMap()
        val body = JSONObject().put("documents", JSONArray(paths.map { "$root/$it" })).also { if (fields.isNotEmpty()) it.put("mask", mask(fields)) }
        return JSONArray(http("$store$root:batchGet", s?.token, body.toString())).objects().mapNotNull { it.optJSONObject("found") }.associate { it.getString("name").removePrefix("$root/") to doc(it) }
    }

    /** The documents of a collection where a field is exactly this. */
    fun where(s: Session?, collection: String, field: String, value: String, fields: List<String>, limit: Int = 500) =
        query(s, collection, test(field, "EQUAL", value), fields, limit)
    /** The documents where a text field starts like this. */
    fun startsWith(s: Session?, collection: String, field: String, value: String, limit: Int, fields: List<String>) =
        query(s, collection, JSONObject().put("compositeFilter", JSONObject().put("op", "AND").put("filters", JSONArray().put(test(field, "GREATER_THAN_OR_EQUAL", value)).put(test(field, "LESS_THAN", value + "\uf8ff")))), fields, limit)
    private fun test(field: String, op: String, value: String) = JSONObject().put("fieldFilter", JSONObject().put("field", JSONObject().put("fieldPath", field)).put("op", op).put("value", typed(value)))
    /** The documents whose time field is from (in milliseconds) or later, oldest first. 0: all that have one. */
    fun changed(s: Session?, collection: String, field: String, from: Long, limit: Int, fields: List<String>) = query(s, collection,
        if (from <= 0) null else JSONObject().put("fieldFilter", JSONObject().put("field", JSONObject().put("fieldPath", field)).put("op", "GREATER_THAN_OR_EQUAL").put("value", JSONObject().put("timestampValue", Instant.ofEpochMilli(from).toString()))),
        fields, limit, field, "ASCENDING")
    /** The documents with the highest value of a field, highest first. */
    fun newest(s: Session?, collection: String, field: String, limit: Int, fields: List<String>) = query(s, collection, null, fields, limit, field)
    private fun query(s: Session?, collection: String, where: JSONObject?, fields: List<String>, limit: Int, order: String? = null, direction: String = "DESCENDING"): List<Doc> {
        val q = JSONObject().put("from", JSONArray().put(JSONObject().put("collectionId", collection))).putOpt("where", where).put("limit", limit)
            .put("select", JSONObject().put("fields", JSONArray(fields.map { JSONObject().put("fieldPath", it) })))
        if (order != null) q.put("orderBy", JSONArray().put(JSONObject().put("field", JSONObject().put("fieldPath", order)).put("direction", direction)))
        return JSONArray(http("$store$root:runQuery", s?.token, JSONObject().put("structuredQuery", q).toString())).objects().mapNotNull { it.optJSONObject("document")?.let(::doc) }
    }

    /**
     * Writes only the named fields (dotted for one inside a map); others in the document stay.
     * times: fields the server fills with its own time. union: list field to (values to add). without: documents that go in the same step.
     * expect: refuse unless the document was last changed then; "" = unless it doesn't exist yet.
     */
    fun merge(s: Session, path: String, fields: JSONObject, mask: List<String>, times: List<String> = emptyList(), union: Pair<String, List<String>>? = null, expect: String? = null, without: List<String> = emptyList()) =
        commit(s, listOf(write(path, fields, mask, times, union, expect)) + without.map { JSONObject().put("delete", "$root/$it") })
    /** All of them, or none. */
    fun commit(s: Session, writes: List<JSONObject>) { http("$store$root:commit", s.token, JSONObject().put("writes", JSONArray(writes)).toString()) }
    /** One write for [commit], as in [merge]. more: a number field that goes up by one. */
    fun write(path: String, fields: JSONObject, mask: List<String>, times: List<String> = emptyList(), union: Pair<String, List<String>>? = null, expect: String? = null, more: String? = null): JSONObject {
        val transforms = JSONArray()
        times.forEach { transforms.put(JSONObject().put("fieldPath", it).put("setToServerValue", "REQUEST_TIME")) }
        union?.let { (f, v) -> transforms.put(JSONObject().put("fieldPath", f).put("appendMissingElements", JSONObject().put("values", JSONArray(v.map(::typed))))) }
        more?.let { transforms.put(JSONObject().put("fieldPath", it).put("increment", typed(1))) }
        val write = JSONObject()
            .put("update", JSONObject().put("name", "$root/$path").put("fields", typed(fields).getJSONObject("mapValue").getJSONObject("fields")))
            .put("updateMask", JSONObject().put("fieldPaths", JSONArray(mask)))
        if (transforms.length() > 0) write.put("updateTransforms", transforms)
        if (expect != null) write.put("currentDocument", if (expect.isEmpty()) JSONObject().put("exists", false) else JSONObject().put("updateTime", expect))
        return write
    }

    fun delete(s: Session, path: String) { http("$store$root:commit", s.token, JSONObject().put("writes", JSONArray().put(JSONObject().put("delete", "$root/$path"))).toString()) }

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
            val error = runCatching { JSONObject(text).getJSONObject("error") }.getOrNull()
            throw CloudError(c.responseCode, error?.optString("message").orEmpty().ifEmpty { "server error" }, error?.optString("status").orEmpty())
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
    is Boolean -> JSONObject().put("booleanValue", v)
    is JSONArray -> JSONObject().put("arrayValue", JSONObject().put("values", JSONArray((0 until v.length()).map { typed(v.get(it)) })))
    is JSONObject -> JSONObject().put("mapValue", JSONObject().put("fields", JSONObject().also { f -> v.keys().forEach { f.put(it, typed(v.get(it))) } }))
    else -> JSONObject().put("stringValue", v as String)
}
