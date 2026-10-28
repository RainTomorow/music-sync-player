package com.musicsync.autotag

/*
 * Track identity (port of bot.py): library files are named "Artist - Title",
 * "Artist - Album - 04 Title", "04 - Artist - Title" or "04 - Title". An earlier bad match can
 * leave tags that name a different recording; searching with them only "confirms" them and
 * fetches that song's lyrics. A filename that names the artist is trusted over tags that
 * contradict it, but only when the album artist confirms the filename.
 */

private const val CONFLICT_MAX = 0.5
private const val AGREE_MIN = 0.7
private val FN_DASH = rx("[$SP]+[-–—][$SP]+")
private val FN_TRACK = rx("^\\p{Nd}{1,3}(?:[$SP]*[-._)][$SP]*|[$SP]+)(?=[^$SP])")
private val FN_NUMBER = rx("^\\p{Nd}{1,3}$EOL")

/** Python's Path(name).stem. */
internal fun pyStem(name: String): String {
    val last = name.substringAfterLast('/')
    val dot = last.lastIndexOf('.')
    return if (dot > 0 && dot < last.length - 1) last.substring(0, dot) else last
}

/** "1 - Pigs [2011 - Remaster]" -> ["1", "Pigs [2011 - Remaster]"]: dashes in brackets don't split. */
private fun dashParts(stem: String): List<String> {
    val parts = ArrayList<String>()
    var start = 0
    for (m in FN_DASH.findAll(stem)) {
        val before = stem.substring(0, m.range.first)
        if (before.count { it in "([{" } > before.count { it in ")]}" }) continue
        parts.add(stem.substring(start, m.range.first).trim())
        start = m.range.last + 1
    }
    parts.add(stem.substring(start).trim())
    return parts.filter { it.isNotEmpty() }
}

private fun hasLetter(s: String) = s.codePoints().anyMatch { Character.isLetter(it) }

/** (artist, title) read from a library filename; what it can't tell is null. */
fun filenameIdentity(name: String?): Pair<String?, String>? {
    val stem = pyStem(name ?: "").trim()
    if ('_' in stem && ' ' !in stem) return null
    val parts = dashParts(stem)
    val (artist, rawTitle) = when {
        parts.size == 3 && FN_NUMBER.containsMatchIn(parts[0]) -> parts[1] to parts[2]
        parts.size == 3 && FN_TRACK.containsMatchIn(parts[2]) -> parts[0] to parts[2]
        parts.size == 2 -> if (FN_NUMBER.containsMatchIn(parts[0])) null to parts[1] else parts[0] to parts[1]
        parts.size == 1 -> null to parts[0]
        else -> return null
    }
    val title = FN_TRACK.replaceFirst(rawTitle, "").trim()
    if (!hasLetter(title)) return null
    return artist?.takeIf { hasLetter(it) } to title
}

/** "latin", "cyrillic" or "other" by majority of letters ("" when there are none). */
internal fun script(text: String): String {
    val letters = fold(text).codePoints().filter { Character.isLetter(it) }.toArray()
    if (letters.isEmpty()) return ""
    val latin = letters.count { it < 128 }
    val cyrillic = letters.count { it in 0x400..0x4FF }
    val counts = linkedMapOf("latin" to latin, "cyrillic" to cyrillic, "other" to letters.size - latin - cyrillic)
    return counts.maxByOrNull { it.value }!!.key
}

/** Romaji can't be checked against kana, but Latin against Cyrillic can (transliteration). */
internal fun comparable(a: String, b: String): Boolean {
    val sa = script(a)
    val sb = script(b)
    return sa.isNotEmpty() && sb.isNotEmpty() && (sa == sb || setOf(sa, sb) == setOf("latin", "cyrillic"))
}

private fun nameScore(a: String, b: String, score: (String, String) -> Double) = maxOf(score(a, b), score(b, a))

internal fun namesConflict(a: String?, b: String?, score: (String, String) -> Double): Boolean =
    !a.isNullOrEmpty() && !b.isNullOrEmpty() && comparable(a, b) && nameScore(a, b, score) < CONFLICT_MAX

/**
 * The filename's (artist, title) when the tags name a different recording, else null. The
 * filename alone is not enough ("A1 - Waiting Around", "06. Glass Road - Remy Holloway"): the artist
 * tag must contradict a filename artist that the album artist confirms, and the album artist
 * must not name the tagged artist too ("Remy Holloway with Calvin Brooks & The Pilots").
 */
fun correctedIdentity(artist: String?, albumArtist: String?, fileName: String?): Pair<String, String>? {
    val fn = filenameIdentity(fileName) ?: return null
    val fnArtist = fn.first
    if (fnArtist.isNullOrEmpty() || artist.isNullOrEmpty() || albumArtist.isNullOrEmpty() || isUnknownArtist(albumArtist)) return null
    fun credited(name: String) = comparable(name, albumArtist) && nameScore(name, albumArtist, ::artistSimilarity) >= AGREE_MIN
    return if (credited(fnArtist) && !credited(artist) && namesConflict(fnArtist, artist, ::artistSimilarity)) {
        fnArtist to fn.second
    } else null
}
