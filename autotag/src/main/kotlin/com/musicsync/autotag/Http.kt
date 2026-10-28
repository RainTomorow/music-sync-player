package com.musicsync.autotag

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

const val USER_AGENT = "GramophonePlus/1.0 (+https://github.com/RainTomorow/music-sync)"
const val BROWSER_UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"

class HttpResponse(val status: Int, val body: ByteArray) {
    val text: String get() = body.toString(Charsets.UTF_8)
}

/** All network I/O of the module goes through this, so tests can replace it. */
fun interface Http {
    /** Response for a 200, null on any error or other status. */
    fun get(url: String, params: List<Pair<String, String>>, headers: Map<String, String>): HttpResponse?
}

fun Http.get(url: String, vararg params: Pair<String, Any>, headers: Map<String, String> = emptyMap()) =
    get(url, params.map { it.first to it.second.toString() }, headers)

fun Http.json(url: String, vararg params: Pair<String, Any>, headers: Map<String, String> = emptyMap()): Any? {
    val r = get(url, params.map { it.first to it.second.toString() }, headers) ?: return null
    return try {
        JSONTokener(r.text).nextValue()
    } catch (_: Exception) {
        null
    }
}

class UrlConnectionHttp(
    private val connectTimeoutMs: Int = 6000,
    private val readTimeoutMs: Int = 15000,
    private val maxBytes: Int = 8 shl 20,
    /** "503 busy" (MusicBrainz under load) is tried again like the Pi tagger: 3 tries, 2 s apart. */
    private val busyRetries: Int = 2,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) : Http {
    override fun get(url: String, params: List<Pair<String, String>>, headers: Map<String, String>): HttpResponse? {
        val full = if (params.isEmpty()) url else url + (if ('?' in url) "&" else "?") + params.joinToString("&") {
            URLEncoder.encode(it.first, "UTF-8") + "=" + URLEncoder.encode(it.second, "UTF-8")
        }
        for (attempt in 0..busyRetries) {
            val (status, response) = fetch(full, headers)
            if (status != 503 || attempt == busyRetries) return response
            sleep(2000)
        }
        return null
    }

    /** The HTTP status (-1 on a network error) and the response of a 200. */
    private fun fetch(full: String, headers: Map<String, String>): Pair<Int, HttpResponse?> {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(full).openConnection() as HttpURLConnection
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept-Encoding", "identity")
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            val status = conn.responseCode
            if (status != 200) {
                conn.errorStream?.close()
                return status to null
            }
            val out = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > maxBytes) return status to null
                }
            }
            status to HttpResponse(status, out.toByteArray())
        } catch (_: IOException) {
            -1 to null
        } catch (_: RuntimeException) {
            -1 to null
        } finally {
            conn?.disconnect()
        }
    }
}

// org.json differs between the JVM and Android (optString on JSON null), so read values explicitly.

internal fun Any?.obj(key: String): JSONObject? = (this as? JSONObject)?.opt(key) as? JSONObject
internal fun Any?.arr(key: String): JSONArray? = (this as? JSONObject)?.opt(key) as? JSONArray
internal fun Any?.raw(key: String): Any? = (this as? JSONObject)?.opt(key)?.takeUnless { it == JSONObject.NULL }

internal fun Any?.str(key: String): String = when (val v = raw(key)) {
    is String -> v
    is Number, is Boolean -> v.toString()
    else -> ""
}

internal fun Any?.bool(key: String): Boolean = truthy(raw(key))

/** Python truthiness of a JSON value. */
internal fun truthy(v: Any?): Boolean = when (v) {
    null, JSONObject.NULL -> false
    is Boolean -> v
    is Number -> v.toDouble() != 0.0
    is String -> v.isNotEmpty()
    is JSONArray -> v.length() > 0
    is JSONObject -> v.length() > 0
    else -> true
}

/** Python's `float(value)` if positive, else null. */
internal fun num(value: Any?): Double? {
    val d = when (value) {
        is Number -> value.toDouble()
        is String -> value.trim().toDoubleOrNull()
        else -> null
    } ?: return null
    return if (d > 0 && !d.isNaN()) d else null
}

internal fun JSONArray?.objects(): List<JSONObject> {
    if (this == null) return emptyList()
    return (0 until length()).mapNotNull { opt(it) as? JSONObject }
}

internal fun JSONArray?.items(): List<Any?> {
    if (this == null) return emptyList()
    return (0 until length()).map { opt(it) }
}
