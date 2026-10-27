package com.musicsync.autotag

import java.util.Locale

private val TIMESTAMP = rx("\\[([0-9]{1,3}):([0-9]{1,2})(?:[.:]([0-9]{1,3}))?\\]")
private val TIMED_LINE = rx("^((?:[$SP]*\\[[0-9]{1,3}:[0-9]{1,2}(?:[.:][0-9]{1,3})?\\])+)($DOT*)$EOL")
private val LRC_DETECT = rx("\\[[0-9]{2}:[0-9]{2}\\.[0-9]{2,3}\\]")
private val CREDIT = rx(
    "^[$SP]*(?:作词|作曲|编曲|制作人|监制|混音|母带|录音|和声|吉他|贝斯|鼓|键盘|弦乐|出品|发行|" +
        "词|曲|op|sp|lyricist|composer|arranger|producer|lyrics by|music by|" +
        "written by|composed by|produced by)[$SP]*[:：]", ignoreCase = true
)
private val INSTRUMENTAL_TEXT = rx(
    "^[^$W]*(?:instrumental|инструментал|no lyrics|lyrics not available|" +
        "纯音乐[，,$SP]*请欣赏|此歌曲为没有填词的纯音乐[，,$SP]*请您欣赏)[^$W]*$EOL", ignoreCase = true
)
private val UNRELEASED = rx("lyrics for this song have yet to be (?:released|transcribed)", ignoreCase = true)
private val META_TAG = rx("^\\[[a-z]+:$DOT*\\]$EOL", ignoreCase = true)
private val BLANK_RUN = rx("\\n{3,}")
private val CJK = rx("[\\x{3040}-\\x{30FF}\\x{3400}-\\x{9FFF}\\x{AC00}-\\x{D7AF}]")
private val CYRILLIC_CHAR = rx("[\\x{0400}-\\x{04FF}]")

/** Lyrics that only say the track has no vocals (music-sync's manual_tagger.INSTRUMENTAL_LYRICS). */
const val INSTRUMENTAL_LYRICS = "[Instrumental]"
private val INSTRUMENTAL_MARKER = rx("^[^$W]*(?:instrumental|инструментал)[^$W]*$EOL", ignoreCase = true)

fun isInstrumentalMarker(text: String?): Boolean = text != null && INSTRUMENTAL_MARKER.containsMatchIn(text)

fun isSynced(text: String?): Boolean = text != null && LRC_DETECT.containsMatchIn(text)

private fun seconds(m: MatchResult): Double {
    val frac = m.groups[3]?.value ?: "0"
    return m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt() + frac.toInt() / Math.pow(10.0, frac.length.toDouble())
}

private fun lines(text: String): List<String> = text.replace("\r\n", "\n").replace("\r", "\n").split("\n")

/**
 * Unify timestamps to [mm:ss.xx] (what players and the dashboard detect) and drop
 * NetEase-style credit lines such as "[00:00.00] 作词 : ...".
 */
fun normalizeSynced(text: String?): String {
    val out = ArrayList<String>()
    for (line in lines(text ?: "")) {
        val m = TIMED_LINE.find(line.trim())
        if (m == null) {
            if (line.trim().isNotEmpty()) out.add(line.trim())
            continue
        }
        val body = m.groupValues[2]
        if (CREDIT.containsMatchIn(body)) continue
        val stamps = TIMESTAMP.findAll(m.groupValues[1]).joinToString("") {
            String.format(Locale.ROOT, "[%02d:%02d.%s]", it.groupValues[1].toInt(), it.groupValues[2].toInt(),
                (it.groups[3]?.value ?: "00").padEnd(2, '0'))
        }
        out.add(stamps + body.trimEnd())
    }
    return out.joinToString("\n").trim()
}

fun syncedToPlain(text: String?): String {
    val out = ArrayList<String>()
    for (line in (text ?: "").split("\n")) {
        val m = TIMED_LINE.find(line.trim())
        if (m != null) out.add(m.groupValues[2].trim())
        else if (!META_TAG.containsMatchIn(line.trim())) out.add(line.trim())
    }
    return normalizePlain(out.joinToString("\n"))
}

fun normalizePlain(text: String?): String =
    BLANK_RUN.replace(lines(text ?: "").joinToString("\n") { it.trimEnd() }, "\n\n").trim()

/** Reason why synced lyrics are unusable, or null if they are fine. */
fun checkSynced(text: String, duration: Double?): String? {
    val times = ArrayList<Double>()
    var timedText = 0
    for (line in text.split("\n")) {
        val m = TIMED_LINE.find(line) ?: continue
        TIMESTAMP.findAll(m.groupValues[1]).forEach { times.add(seconds(it)) }
        if (m.groupValues[2].trim().isNotEmpty()) timedText++
    }
    if (timedText < 3) return "too few timed lines"
    if (times.toSet().size < 3) return "timestamps are fake (all identical)"
    val last = times.max()
    if (duration != null && duration != 0.0 && last > duration + 1.5) {
        return "timestamps run past the end of the track (${fmtTime(last)} > ${fmtTime(duration)})"
    }
    return null
}

fun checkPlain(text: String): String? {
    val body = text.trim()
    if (INSTRUMENTAL_TEXT.containsMatchIn(body)) return "instrumental"
    if (UNRELEASED.containsMatchIn(body)) return "placeholder text"
    if (body.split("\n").count { it.trim().isNotEmpty() } < 2 || body.codePointCount(0, body.length) < 20) {
        return "too short"
    }
    return null
}

/**
 * A title written in Cyrillic/CJK whose lyrics contain none of that script is almost
 * always a translation or a different song.
 */
internal fun scriptMismatch(title: String, text: String): Boolean {
    val letters = splitTitle(title).first.codePoints().filter { Character.isLetter(it) }.toArray()
    if (letters.isEmpty()) return false
    for (pattern in listOf(CYRILLIC_CHAR, CJK)) {
        if (letters.count { pattern.matches(String(Character.toChars(it))) }.toDouble() / letters.size >= 0.5) {
            val sample = text.codePoints().limit(3000).filter { Character.isLetter(it) }.toArray()
            return sample.isNotEmpty() &&
                sample.count { pattern.matches(String(Character.toChars(it))) }.toDouble() / sample.size < 0.1
        }
    }
    return false
}
