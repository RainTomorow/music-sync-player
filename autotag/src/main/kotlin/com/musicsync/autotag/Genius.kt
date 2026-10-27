package com.musicsync.autotag

import org.json.JSONObject

/*
 * Genius lyrics pages: text of div[data-lyrics-container] blocks without the header and
 * the data-exclude-from-selection widgets, falling back to window.__PRELOADED_STATE__.
 */

private val VOID = setOf("br", "img", "hr", "input", "meta", "link", "wbr", "source", "area", "col", "embed")

private class LyricsCollector {
    var level = 0
    var skipAt = 0
    val parts = ArrayList<String>()

    fun start(tag: String, attrs: Map<String, String?>) {
        if (level == 0) {
            if (tag == "div" && attrs["data-lyrics-container"] == "true") {
                level = 1
                if (parts.isNotEmpty()) parts.add("\n")
            }
            return
        }
        if (tag in VOID) {
            if (tag == "br" && skipAt == 0) parts.add("\n")
            return
        }
        level++
        if (skipAt == 0 && (attrs["data-exclude-from-selection"] == "true" ||
                "LyricsHeader" in (attrs["class"] ?: ""))
        ) skipAt = level
    }

    fun startEnd(tag: String, attrs: Map<String, String?>) {
        if (tag in VOID) start(tag, attrs)
    }

    fun end(tag: String) {
        if (level == 0 || tag in VOID) return
        if (skipAt == level) skipAt = 0
        level--
    }

    fun data(text: String) {
        if (level > 0 && skipAt == 0) parts.add(text)
    }
}

private fun isAsciiLetter(c: Char) = c in 'a'..'z' || c in 'A'..'Z'
private fun isSpace(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000c'

/** Minimal tokenizer with the parts of Python's HTMLParser behaviour the collector relies on. */
private fun feed(html: String, sink: LyricsCollector) {
    var i = 0
    val n = html.length
    val text = StringBuilder()
    fun flush() {
        if (text.isNotEmpty()) {
            sink.data(unescapeHtml(text.toString()))
            text.setLength(0)
        }
    }
    while (i < n) {
        val c = html[i]
        if (c != '<' || i + 1 >= n) {
            text.append(c); i++; continue
        }
        val next = html[i + 1]
        when {
            html.startsWith("<!--", i) -> {
                flush()
                val close = html.indexOf("-->", i + 4)
                if (close < 0) return
                i = close + 3
            }
            next == '!' || next == '?' -> {
                flush()
                val close = html.indexOf('>', i + 2)
                if (close < 0) return
                i = close + 1
            }
            next == '/' && i + 2 < n && isAsciiLetter(html[i + 2]) -> {
                flush()
                val close = html.indexOf('>', i + 2)
                if (close < 0) return
                val name = html.substring(i + 2, close).trim().takeWhile { !isSpace(it) && it != '/' }.lowercase()
                sink.end(name)
                i = close + 1
            }
            isAsciiLetter(next) -> {
                flush()
                val tag = parseStartTag(html, i) ?: return
                if (tag.selfClosing) sink.startEnd(tag.name, tag.attrs) else sink.start(tag.name, tag.attrs)
                i = tag.end
                if (!tag.selfClosing && (tag.name == "script" || tag.name == "style")) {
                    val close = html.indexOf("</${tag.name}", i, ignoreCase = true)
                    if (close < 0) return
                    if (close > i) sink.data(html.substring(i, close))
                    i = close
                }
            }
            else -> {
                text.append(c); i++
            }
        }
    }
    flush()
}

private class StartTag(val name: String, val attrs: Map<String, String?>, val selfClosing: Boolean, val end: Int)

private fun parseStartTag(html: String, from: Int): StartTag? {
    var i = from + 1
    val n = html.length
    val nameStart = i
    while (i < n && !isSpace(html[i]) && html[i] != '>' && html[i] != '/') i++
    val name = html.substring(nameStart, i).lowercase()
    val attrs = LinkedHashMap<String, String?>()
    while (i < n) {
        while (i < n && (isSpace(html[i]) || (html[i] == '/' && i + 1 < n && html[i + 1] != '>'))) i++
        if (i >= n) return null
        if (html[i] == '>') return StartTag(name, attrs, false, i + 1)
        if (html.startsWith("/>", i)) return StartTag(name, attrs, true, i + 2)
        val keyStart = i
        while (i < n && !isSpace(html[i]) && html[i] != '=' && html[i] != '>' && !html.startsWith("/>", i)) i++
        val key = html.substring(keyStart, i).lowercase()
        while (i < n && isSpace(html[i])) i++
        var value: String? = null
        if (i < n && html[i] == '=') {
            i++
            while (i < n && isSpace(html[i])) i++
            if (i < n && (html[i] == '"' || html[i] == '\'')) {
                val q = html[i]
                val close = html.indexOf(q, i + 1)
                if (close < 0) return null
                value = unescapeHtml(html.substring(i + 1, close))
                i = close + 1
            } else {
                val vs = i
                while (i < n && !isSpace(html[i]) && html[i] != '>') i++
                value = unescapeHtml(html.substring(vs, i))
            }
        }
        if (key.isNotEmpty()) attrs[key] = value
    }
    return null
}

private val ENTITIES = mapOf(
    "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
    "hellip" to "…", "mdash" to "—", "ndash" to "–", "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“",
    "rdquo" to "”", "laquo" to "«", "raquo" to "»", "copy" to "©", "reg" to "®", "trade" to "™",
    "shy" to "­", "zwj" to "‍", "zwnj" to "‌", "middot" to "·", "bull" to "•",
)
private val LEGACY = setOf("amp", "lt", "gt", "quot", "nbsp", "copy", "reg")
private val CP1252 = mapOf(
    0x80 to 0x20AC, 0x82 to 0x201A, 0x84 to 0x201E, 0x85 to 0x2026, 0x91 to 0x2018, 0x92 to 0x2019,
    0x93 to 0x201C, 0x94 to 0x201D, 0x96 to 0x2013, 0x97 to 0x2014, 0x99 to 0x2122,
)
private val ENTITY = rx("&(?:#([0-9]+);?|#[xX]([0-9a-fA-F]+);?|([A-Za-z][A-Za-z0-9]*)(;?))")

internal fun unescapeHtml(text: String): String {
    if ('&' !in text) return text
    return ENTITY.replace(text) { m ->
        val dec = m.groups[1]?.value
        val hex = m.groups[2]?.value
        when {
            dec != null || hex != null -> {
                val cp = if (dec != null) dec.toLongOrNull() else hex?.toLongOrNull(16)
                val mapped = if (cp == null || cp > 0x10FFFF) 0 else CP1252[cp.toInt()] ?: cp.toInt()
                if (mapped == 0 || mapped in 0xD800..0xDFFF) "�" else String(Character.toChars(mapped))
            }
            else -> {
                val name = m.groupValues[3]
                val semi = m.groupValues[4].isNotEmpty()
                val value = ENTITIES[name]
                if (value != null && (semi || name in LEGACY)) value else m.value
            }
        }
    }
}

private val HEADER = rx("^[$SP]*\\p{Nd}*[$SP]*Contributors?[\\s\\S]*?Lyrics")
private val TICKETS = rx("^(?:See $DOT+ Live|Get tickets as low as $DOT+)$EOL")
private val EMBED_TAIL = rx("\\p{Nd}*Embed$EOL")

private fun cleanGenius(text: String): String {
    val noHeader = HEADER.replaceFirst(text, "")
    val kept = noHeader.split("\n").map { it.trim() }
        .filter { it != "You might also like" && it != "Embed" && !TICKETS.containsMatchIn(it) }
    return normalizePlain(EMBED_TAIL.replaceFirst(kept.joinToString("\n").trimEnd(), ""))
}

private val JS_SIMPLE = mapOf('n' to "\n", 'r' to "\r", 't' to "\t", 'b' to "\b", 'f' to "\u000c", 'v' to "\u000b", '0' to "\u0000")
private val JS_ESCAPE = rx("\\\\(x[0-9a-fA-F]{2}|u\\{[0-9a-fA-F]+\\}|u[0-9a-fA-F]{4}|\\r\\n|[\\s\\S])")

internal fun decodeJsString(literal: String): String = JS_ESCAPE.replace(literal) { m ->
    val esc = m.groupValues[1]
    when {
        (esc[0] == 'x' || esc[0] == 'u') && esc.length > 1 ->
            String(Character.toChars(esc.substring(1).trim('{', '}').toInt(16)))
        esc == "\n" || esc == "\r" || esc == "\r\n" || esc == " " || esc == " " -> ""
        else -> JS_SIMPLE[esc[0]]?.takeIf { esc.length == 1 } ?: esc
    }
}

private fun preloadedState(page: String): String? {
    val marker = "window.__PRELOADED_STATE__"
    var from = 0
    while (true) {
        val at = page.indexOf(marker, from)
        if (at < 0) return null
        from = at + 1
        var p = at + marker.length
        while (p < page.length && (Character.isWhitespace(page[p]) || Character.isSpaceChar(page[p]))) p++
        if (p >= page.length || page[p] != '=') continue
        p++
        while (p < page.length && (Character.isWhitespace(page[p]) || Character.isSpaceChar(page[p]))) p++
        if (!page.startsWith("JSON.parse('", p)) continue
        p += "JSON.parse('".length
        val start = p
        var ok = false
        while (p < page.length) {
            val c = page[p]
            if (c == '\\') {
                if (p + 1 >= page.length) break
                p += 2
                continue
            }
            if (c == '\'') {
                ok = p + 1 < page.length && page[p + 1] == ')'
                break
            }
            p++
        }
        if (ok) return page.substring(start, p)
    }
}

fun parseGeniusHtml(page: String): String {
    val start = page.indexOf("data-lyrics-container")
    if (start != -1) {
        val collector = LyricsCollector()
        feed(page.substring(maxOf(0, page.lastIndexOf("<div", start))), collector)
        val text = cleanGenius(collector.parts.joinToString(""))
        if (text.isNotEmpty()) return text
    }
    val literal = preloadedState(page) ?: return ""
    val body = try {
        JSONObject(decodeJsString(literal)).getJSONObject("songPage").getJSONObject("lyricsData")
            .getJSONObject("body").get("html") as? String
    } catch (_: Exception) {
        null
    } ?: return ""
    val collector = LyricsCollector()
    feed("<div data-lyrics-container=\"true\">${body.replace("\n", "")}</div>", collector)
    return cleanGenius(collector.parts.joinToString(""))
}
