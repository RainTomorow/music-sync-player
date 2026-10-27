package com.musicsync.autotag

import org.json.JSONArray
import org.json.JSONObject

/** Routes requests by URL prefix; a handler gets the query params and returns a payload or null. */
class FakeWeb(private val routes: Map<String, (Map<String, String>) -> Any?>) : Http {
    val calls = ArrayList<Pair<String, Map<String, String>>>()

    override fun get(url: String, params: List<Pair<String, String>>, headers: Map<String, String>): HttpResponse? {
        val p = params.toMap()
        calls.add(url to p)
        for ((prefix, handler) in routes) {
            if (url.startsWith(prefix)) {
                val payload = handler(p) ?: return null
                val body = when (payload) {
                    is ByteArray -> payload
                    is String -> payload.toByteArray()
                    else -> payload.toString().toByteArray()
                }
                return HttpResponse(200, body)
            }
        }
        return null
    }

    fun count(prefix: String) = calls.count { it.first.startsWith(prefix) }
}

fun json(vararg pairs: Pair<String, Any?>): JSONObject = JSONObject().apply {
    for ((k, v) in pairs) put(k, v ?: JSONObject.NULL)
}

fun jsonArray(vararg items: Any?): JSONArray = JSONArray().apply { items.forEach { put(it ?: JSONObject.NULL) } }

fun always(payload: Any?): (Map<String, String>) -> Any? = { payload }
