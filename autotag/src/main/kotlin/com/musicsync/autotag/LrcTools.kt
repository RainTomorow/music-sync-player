package com.musicsync.autotag

import java.util.Locale

private val STAMP = Regex("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]")
private val LINE_STAMPS = Regex("^((?:\\s*\\[\\d{1,3}:\\d{1,2}(?:[.:]\\d{1,3})?])+)(.*)$")

private fun stampMs(m: MatchResult): Long {
    val frac = m.groupValues[3]
    val fracMs = if (frac.isEmpty()) 0 else (frac.toLong() * 1000 / Math.pow(10.0, frac.length.toDouble()).toLong())
    return m.groupValues[1].toLong() * 60_000 + m.groupValues[2].toLong() * 1000 + fracMs
}

fun formatStamp(ms: Long): String {
    val t = ms.coerceAtLeast(0)
    return String.format(Locale.ROOT, "[%02d:%02d.%02d]", t / 60_000, t / 1000 % 60, t % 1000 / 10)
}

/** Every timestamp moved by [deltaMs] (clamped at zero); metadata lines like [ar:...] are kept. */
fun shiftLrc(text: String, deltaMs: Long): String = text.split("\n").joinToString("\n") { line ->
    val m = LINE_STAMPS.find(line) ?: return@joinToString line
    STAMP.replace(m.groupValues[1]) { formatStamp(stampMs(it) + deltaMs) } + m.groupValues[2]
}

/** Timed lines as (start ms, text), in file order. */
fun lrcLines(text: String): List<Pair<Long, String>> = text.split("\n").flatMap { line ->
    val m = LINE_STAMPS.find(line.trim()) ?: return@flatMap emptyList()
    STAMP.findAll(m.groupValues[1]).map { stampMs(it) to m.groupValues[2].trim() }.toList()
}.sortedBy { it.first }

fun lastStampMs(text: String): Long? = lrcLines(text).maxOfOrNull { it.first }

/** Sets (or replaces) the timestamp of line [index] (0-based, counting non-blank lines). */
fun stampLine(text: String, index: Int, ms: Long): String {
    var seen = -1
    return text.split("\n").joinToString("\n") { line ->
        if (line.isBlank()) return@joinToString line
        seen++
        if (seen != index) return@joinToString line
        val body = LINE_STAMPS.find(line)?.groupValues?.get(2) ?: line
        formatStamp(ms) + body.trimStart()
    }
}
