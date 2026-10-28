package com.musicsync.autotag

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.Normalizer
import java.util.Locale

/*
 * Name matching shared by the lyrics, MusicBrainz and cover lookups: a port of the
 * music-sync server's lyrics.py. Python regex semantics are spelled out explicitly
 * (word chars, \b, \s, '.' and '$') so the JVM and Android's ICU engine agree.
 */

internal const val W = "\\p{L}\\p{N}_"
internal const val WB = "(?<![$W])"
internal const val WE = "(?![$W])"
internal const val SP = "\\s\\p{Z}\\x{1C}-\\x{1F}\\x{85}"
internal const val DOT = "[^\\n]"
internal const val EOL = "(?=\\n?\\z)"

internal fun rx(pattern: String, ignoreCase: Boolean = false) =
    if (ignoreCase) Regex(pattern, RegexOption.IGNORE_CASE) else Regex(pattern)

internal fun casefold(text: String): String =
    text.uppercase(Locale.ROOT).lowercase(Locale.ROOT).replace("ß", "ss").replace('ς', 'σ')

private val FOLD = mapOf('ø' to "o", 'æ' to "ae", 'œ' to "oe", 'ł' to "l", 'đ' to "d", 'ı' to "i",
    '&' to " and ", '＆' to " and ")

private val TRANSLIT = mapOf(
    'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'ґ' to "g", 'д' to "d", 'е' to "e", 'ё' to "e",
    'є' to "ye", 'ж' to "zh", 'з' to "z", 'и' to "i", 'і' to "i", 'ї' to "yi", 'й' to "y", 'к' to "k",
    'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t",
    'у' to "u", 'ф' to "f", 'х' to "kh", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "shch",
    'ъ' to "", 'ы' to "y", 'ь' to "", 'э' to "e", 'ю' to "yu", 'я' to "ya",
)

private fun translate(text: String, table: Map<Char, String>): String {
    val sb = StringBuilder(text.length)
    for (ch in text) sb.append(table[ch] ?: ch)
    return sb.toString()
}

internal fun foldChars(text: String): String = translate(casefold(text), FOLD)

/** Casefold and strip accents, keeping letters of every script. */
fun fold(text: String?): String {
    val nfkd = Normalizer.normalize(foldChars(text ?: ""), Normalizer.Form.NFKD)
    val sb = StringBuilder(nfkd.length)
    nfkd.codePoints().forEach { if (Character.getType(it) != Character.NON_SPACING_MARK.toInt()) sb.appendCodePoint(it) }
    return sb.toString()
}

internal fun isWordChar(cp: Int): Boolean = Character.isLetter(cp) || when (Character.getType(cp)) {
    Character.DECIMAL_DIGIT_NUMBER.toInt(), Character.LETTER_NUMBER.toInt(), Character.OTHER_NUMBER.toInt() -> true
    else -> false
}

private fun keepWordChars(text: String): String {
    val sb = StringBuilder(text.length)
    text.codePoints().forEach { if (isWordChar(it)) sb.appendCodePoint(it) }
    return sb.toString()
}

/** Words (letters/digits of any script) of already folded text. */
internal fun words(folded: String): List<String> {
    val out = ArrayList<String>()
    val sb = StringBuilder()
    folded.codePoints().forEach {
        if (isWordChar(it)) sb.appendCodePoint(it)
        else if (sb.isNotEmpty()) { out.add(sb.toString()); sb.setLength(0) }
    }
    if (sb.isNotEmpty()) out.add(sb.toString())
    return out
}

fun compact(text: String?): String = keepWordChars(fold(text))

private fun latin(text: String?): String = compact(translate(casefold(text ?: ""), TRANSLIT))

private val CYRILLIC = rx("[\\x{0400}-\\x{04FF}]")

internal fun hasCyrillic(text: String?): Boolean = text != null && CYRILLIC.containsMatchIn(text)

internal fun ratio(a: String, b: String): Double = SequenceMatcher(a, b).ratio()

/** 0..1 similarity of two names; Cyrillic is compared to Latin by transliteration. */
fun similarity(a: String?, b: String?): Double {
    val ca = compact(a)
    val cb = compact(b)
    if (ca.isEmpty() || cb.isEmpty()) return 0.0
    if (ca == cb) return 1.0
    var r = ratio(ca, cb)
    if (hasCyrillic(a) != hasCyrillic(b)) {
        val la = latin(a)
        val lb = latin(b)
        if (la.isNotEmpty() && lb.isNotEmpty()) r = maxOf(r, if (la == lb) 1.0 else ratio(la, lb))
    }
    return r
}

internal fun stripChars(text: String, chars: String): String = text.trim { it in chars }

/** Python's "%.Nf" (round half to even on the exact binary value). */
internal fun pyFixed(value: Double, digits: Int): String =
    BigDecimal(value).setScale(digits, RoundingMode.HALF_EVEN).toPlainString()

fun fmtTime(seconds: Double?): String {
    if (seconds == null) return "?"
    val s = Math.rint(seconds).toLong()
    return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
}

// --- Titles -----------------------------------------------------------------

private const val OPEN = "([{（【「"
private const val CLOSE = ")]}）】」"
internal val BRACKETED = rx("[$SP]*[(\\[{（【「][^)\\]}）】」]*[)\\]}）】」]")
internal val DASH_TAIL = rx("[$SP]+[-–—|][$SP]+($DOT+)$EOL")
internal val FEAT_TAIL = rx("[$SP]+(?:feat\\.?|ft\\.?|featuring|при участии)[$SP]+$DOT*$EOL", ignoreCase = true)
internal val TRACK_NO = rx("^\\p{Nd}{1,3}[$SP]*[-._)][$SP]*(?=[^$SP])")
internal val YEAR = rx("^(?:19|20)\\p{Nd}\\p{Nd}$EOL")
private val NOISE_LEAD = setOf("feat", "ft", "featuring", "with", "prod", "from", "при")
internal val NOISE_WORDS = setOf(
    "official", "music", "lyric", "lyrics", "audio", "video", "videoclip", "clip", "hd", "hq",
    "4k", "1080p", "720p", "explicit", "clean", "visualizer", "visualiser", "remaster",
    "remastered", "digital", "radio", "edit", "single", "album", "version", "original", "mix",
    "mono", "stereo", "bonus", "track", "mv", "m", "v", "full", "premiere", "new", "the",
    "официальное", "официальный", "видео", "клип", "аудио", "премьера", "текст",
)
internal val SPACES = rx("[$SP]+")
private val VERSION = rx(
    "$WB(live|remix|rmx|rework|bootleg|mashup|acoustic|unplugged|demo|cover|reprise|" +
        "sped up|speed up|slowed|reverb|nightcore|8d|orchestral|symphonic|" +
        "a ?cappella|acapella|remake|ремикс|акустика|концерт)$WE"
)
internal val NO_VOCALS = rx(
    "$WB(instrumental|inst|karaoke|off vocal|backing track|minus one|минус|минусовка)$WE" +
        "|伴奏|纯音乐|カラオケ|オフボーカル|インスト"
)
private val VERSION_ALIASES = mapOf(
    "rmx" to "remix", "ремикс" to "remix", "speed up" to "sped up", "acapella" to "a cappella",
    "acappella" to "a cappella", "акустика" to "acoustic", "концерт" to "live",
)

private fun isNoise(text: String): Boolean {
    val w = words(fold(text))
    if (w.isEmpty()) return true
    return w[0] in NOISE_LEAD || w.all { it in NOISE_WORDS || YEAR.containsMatchIn(it) }
}

/** ("core title", "descriptors"): brackets, feat. and version/noise tails removed. */
fun splitTitle(title: String?): Pair<String, String> {
    val t = (title ?: "").trim()
    val desc = BRACKETED.findAll(t).map { stripChars(it.value, " $OPEN$CLOSE") }.toMutableList()
    var core = BRACKETED.replace(t, "").trim()
    FEAT_TAIL.find(core)?.let {
        desc.add(it.value.trim())
        core = core.substring(0, it.range.first).trim()
    }
    DASH_TAIL.find(core)?.let {
        val tail = it.groupValues[1]
        if (isNoise(tail) || VERSION.containsMatchIn(fold(tail)) || NO_VOCALS.containsMatchIn(fold(tail))) {
            desc.add(tail)
            core = core.substring(0, it.range.first).trim()
        }
    }
    if (compact(core).isEmpty()) {
        core = t.map { if (it in OPEN || it in CLOSE) ' ' else it }.joinToString("").trim()
    }
    return core to desc.joinToString(" ")
}

/**
 * Title for search queries: noise like "(Official Video)" or "- Remastered 2009"
 * removed, meaningful versions like "(Live)" kept.
 */
fun searchTitle(title: String?): String {
    var t = FEAT_TAIL.replace((title ?: "").trim(), "")
    t = BRACKETED.replace(t) { if (isNoise(it.value)) "" else it.value }
    DASH_TAIL.find(t)?.let { if (isNoise(it.groupValues[1])) t = t.substring(0, it.range.first) }
    t = SPACES.replace(t, " ").trim()
    return t.ifEmpty { (title ?: "").trim() }
}

fun versionMarkers(title: String?): Set<String> {
    val desc = fold(splitTitle(title).second)
    val found = VERSION.findAll(desc).map { VERSION_ALIASES[it.groupValues[1]] ?: it.groupValues[1] }.toMutableSet()
    if (NO_VOCALS.containsMatchIn(fold(title))) found.add("instrumental")
    return found
}

private val INSTRUMENTAL_WORDS = setOf("instrumental", "inst", "инструментал", "纯音乐", "インスト")

/**
 * "Song (Instrumental)", "Song [Inst. ver.]", "Song - Instrumental Version": a bracket or dash
 * tail made only of an instrumental marker and noise words. Karaoke and off-vocal versions don't
 * count (their lyrics are sung along to), nor does "Live at the ... Inst.".
 */
fun isInstrumentalTitle(title: String?): Boolean {
    val t = (title ?: "").trim()
    val parts = BRACKETED.findAll(t).map { it.value }.toMutableList()
    DASH_TAIL.find(BRACKETED.replace(t, "").trim())?.let { parts.add(it.groupValues[1]) }
    return parts.any { part ->
        val w = words(fold(part))
        w.any { it in INSTRUMENTAL_WORDS } &&
            w.all { it in INSTRUMENTAL_WORDS || it in NOISE_WORDS || it == "ver" || YEAR.containsMatchIn(it) }
    }
}

fun titleSimilarity(query: String?, cand: String?): Double =
    maxOf(similarity(splitTitle(query).first, splitTitle(cand).first), similarity(query, cand))

// --- Artists ----------------------------------------------------------------

private val ARTIST_SEP = rx(
    "[$SP]*(?:,|;|/|\\+|×|[$SP]x[$SP]|${WB}and$WE|${WB}with$WE|${WB}vs\\.?|${WB}feat\\.?|${WB}ft\\.?|" +
        "${WB}featuring$WE|${WB}и$WE|、|，)[$SP]*"
)
internal val FEAT_CREDIT = rx("[$SP]*[(\\[]?[$SP]*$WB(?:feat\\.?|ft\\.?|featuring|with)[$SP]$DOT*$EOL", ignoreCase = true)
private val THE = rx("^the[$SP]+")
private val UNKNOWN_ARTISTS = setOf(
    "", "unknown", "unknown artist", "various", "various artists", "va",
    "[unknown]", "<unknown>", "неизвестен", "неизвестный исполнитель", "未知",
)

/** Straight quotes and dashes (bot.py's sanitize_quotes): the Pi writes every tag this way. */
fun sanitizeQuotes(text: String): String = buildString(text.length) {
    for (c in text) append(
        when (c) {
            '‘', '’', '‚', '`', '´' -> '\''
            '“', '”' -> '"'
            in '‐'..'―' -> '-'
            else -> c
        }
    )
}

fun isUnknownArtist(name: String?): Boolean = stripChars(fold(name), " []<>") in UNKNOWN_ARTISTS

internal fun artistParts(name: String?): Pair<String, List<String>> {
    val full = THE.replaceFirst(foldChars(name ?: "").trim(), "")
    val parts = ARTIST_SEP.split(full).map { THE.replaceFirst(it.trim(), "") }
    return full to parts.filter { p -> compact(p).let { it.codePointCount(0, it.length) >= 3 } }
}

/** "Зима (Zima)" -> ["Зима (Zima)", "Зима", "Zima"] (Genius/Discogs style aliases). */
internal fun artistAliases(name: String): List<String> {
    val out = mutableListOf(name)
    val inner = BRACKETED.findAll(name).map { stripChars(it.value, " $OPEN$CLOSE") }.toList()
    if (inner.isNotEmpty() && FEAT_CREDIT.matchesAt(" " + inner[0], 0).not()) {
        out.add(BRACKETED.replace(name, "").trim())
        out.addAll(inner)
    }
    return out.filter { compact(it).isNotEmpty() }
}

/**
 * Short names differing by a replaced letter are different artists ("Kooks"/"Hooks");
 * dropped characters are stylization ("Ke$ha"/"Kesha").
 */
private fun substitutedShortName(a: String, b: String): Boolean {
    val ca = compact(a)
    val cb = compact(b)
    val len = minOf(ca.codePointCount(0, ca.length), cb.codePointCount(0, cb.length))
    if (len > 8 || hasCyrillic(a) != hasCyrillic(b)) return false
    return SequenceMatcher(ca, cb).hasReplace()
}

private fun artistScore(query: String, cand: String): Double {
    val (qf, qparts) = artistParts(query)
    val (cf, cparts) = artistParts(cand)
    var full = similarity(qf, cf)
    if (full >= 0.999) return full
    if (substitutedShortName(qf, cf)) full = minOf(full, 0.6)
    var best = 0.0
    for ((i, qp) in qparts.withIndex()) {
        for (cp in cparts) {
            if (similarity(qp, cp) == 1.0) best = maxOf(best, if (i == 0) 0.9 else 0.8)
        }
    }
    return maxOf(full, best)
}

/**
 * Full-name similarity, or partial credit when one credited artist matches exactly
 * (the query's main artist counts more than a featured one).
 */
fun artistSimilarity(query: String?, cand: String?): Double {
    var best = 0.0
    for (q in artistAliases(query ?: "")) for (c in artistAliases(cand ?: "")) best = maxOf(best, artistScore(q, c))
    return best
}

private val PERSON_JOINERS = rx("&|${WB}and$WE|${WB}the$WE")

/** "Cash, Johnny" -> "Johnny Cash"; null for names that merely contain a comma. */
fun naturalOrderName(name: String): String? {
    val idx = name.indexOf(',')
    if (idx < 0) return null
    val last = name.substring(0, idx).trim()
    val first = name.substring(idx + 1).trim()
    if (last.isEmpty() || first.isEmpty() || ' ' in last || first.split(SPACES).count { it.isNotEmpty() } > 3 ||
        PERSON_JOINERS.containsMatchIn(fold(first))
    ) return null
    return "$first $last"
}
