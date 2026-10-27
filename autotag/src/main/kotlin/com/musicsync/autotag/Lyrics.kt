package com.musicsync.autotag

import kotlin.math.abs

/*
 * Lyrics lookup across LRCLIB, NetEase and Genius with strict matching (port of the
 * music-sync server's lyrics.py). Every candidate is scored on title, artist, duration
 * and album; synced lyrics must also fit the track's duration.
 */

const val LRCLIB_GET = "https://lrclib.net/api/get"
const val LRCLIB_SEARCH = "https://lrclib.net/api/search"
const val NETEASE_SEARCH = "https://music.163.com/api/search/pc"
const val NETEASE_LYRIC = "https://music.163.com/api/song/lyric"
const val GENIUS_SEARCH = "https://genius.com/api/search/song"
private val NETEASE_HEADERS = mapOf("User-Agent" to BROWSER_UA, "Referer" to "https://music.163.com/")
private val GENIUS_HEADERS = mapOf("User-Agent" to BROWSER_UA)

const val TITLE_MIN = 0.88
const val ARTIST_MIN = 0.8
const val ACCEPT_MIN = 0.78

class Query(
    val artists: List<String>,
    val titles: List<String>,
    val album: String,
    val duration: Double?,
    val pairs: List<Pair<String, String>>,
)

enum class LyricsKind { SYNCED, PLAIN, INSTRUMENTAL }

class Candidate(
    val source: String,
    val artist: String,
    val title: String,
    val album: String = "",
    val duration: Double? = null,
    synced: String? = null,
    plain: String? = null,
    var instrumental: Boolean = false,
    val url: String = "",
    val ref: Any? = null,
    val artistAlt: String = "",
) {
    // Empty text counts as no text, like the Python reference's truthiness checks.
    var synced: String? = synced?.ifEmpty { null }
        set(value) { field = value?.ifEmpty { null } }
    var plain: String? = plain?.ifEmpty { null }
        set(value) { field = value?.ifEmpty { null } }
    var score = 0.0
    var ok = false
    var delta: Double? = null
    val reasons = ArrayList<String>()

    val kind: LyricsKind?
        get() = when {
            instrumental -> LyricsKind.INSTRUMENTAL
            synced != null -> LyricsKind.SYNCED
            plain != null -> LyricsKind.PLAIN
            else -> null
        }

    val text: String get() = synced ?: plain ?: ""

    fun describe() = "$source: $artist - $title (${fmtTime(duration)})"

    override fun toString() = "${describe()} ${kind?.name?.lowercase()} ok=$ok score=${pyFixed(score, 3)} $reasons"
}

private fun <T> uniq(items: List<T>, key: (T) -> Any?): List<T> {
    val seen = HashSet<Any>()
    val out = ArrayList<T>()
    for (it in items) {
        val k = key(it) ?: continue
        if (k is String && k.isEmpty()) continue
        if (seen.add(k)) out.add(it)
    }
    return out
}

/**
 * Scoring variants plus ordered search pairs, from tag variants given most trusted
 * first. An "Artist - Title" crammed into the title tag is split.
 */
fun makeQuery(artists: List<String?>, titles: List<String?>, album: String? = "", duration: Double? = null): Query {
    val arts = artists.filterNotNull().map { it.trim() }.filter { it.isNotEmpty() && !isUnknownArtist(it) }.toMutableList()
    val tits = titles.filterNotNull().map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
    for (t in tits.toList()) {
        val idx = t.indexOf(" - ")
        if (idx >= 0) {
            val left = t.substring(0, idx)
            val right = t.substring(idx + 3)
            if (right.trim().isNotEmpty()) {
                if (arts.isEmpty()) {
                    arts.add(left.trim())
                    tits.add(tits.indexOf(t), right.trim())
                } else if (arts.any { artistSimilarity(it, left) >= 0.85 }) {
                    tits.add(tits.indexOf(t), right.trim())
                }
            }
        }
        val stripped = TRACK_NO.replace(t, "")
        if (stripped != t) tits.add(stripped)
    }
    val variants = uniq(arts.flatMap { listOfNotNull(naturalOrderName(it), it) }) { compact(it) }
    val uniqTitles = uniq(tits) { compact(it) }
    val searchArtists = uniq(variants + variants.map { FEAT_CREDIT.replace(it, "") }) { compact(it) }
    val searchTitles = uniq(uniqTitles.map { searchTitle(it) } + uniqTitles.map { splitTitle(it).first }) { compact(it) }
    val pairs = uniq(searchTitles.flatMap { t -> searchArtists.map { a -> a to t } }) { p ->
        val ca = compact(p.first)
        val ct = compact(p.second)
        if (ca.isNotEmpty() && ct.isNotEmpty()) ca to ct else null
    }
    return Query(variants, uniqTitles, (album ?: "").trim(), duration?.takeIf { it != 0.0 }, pairs)
}

private val GENERIC_TITLES = setOf(
    "intro", "outro", "interlude", "skit", "untitled", "prelude", "bonustrack",
    "hiddentrack", "instrumental", "theme", "maintheme", "вступление", "интро", "аутро",
)

private fun tolerances(duration: Double) =
    Triple(maxOf(4.0, 0.02 * duration), maxOf(20.0, 0.15 * duration), maxOf(45.0, 0.35 * duration))

/** Score metadata (no lyrics text needed). Sets ok/score/reasons. */
fun scoreCandidate(q: Query, c: Candidate, strict: Boolean = false): Boolean {
    c.ok = false
    c.reasons.clear()
    val bestTitle = q.titles.maxByOrNull { titleSimilarity(it, c.title) } ?: ""
    val t = titleSimilarity(bestTitle, c.title)
    val names = listOf(c.artist, c.artistAlt).filter { it.isNotEmpty() }
    var a = 0.0
    for (qa in q.artists) for (n in names) a = maxOf(a, artistSimilarity(qa, n))
    c.delta = if (q.duration != null && c.duration != null) abs(q.duration - c.duration) else null
    val (titleMin, artistMin) = if (strict) 0.92 to 0.85 else TITLE_MIN to ARTIST_MIN
    if (t < titleMin) c.reasons.add("title differs (${pyFixed(t, 2)})")
    if (a < artistMin) c.reasons.add("artist differs (${pyFixed(a, 2)})")
    val generic = compact(splitTitle(bestTitle).first) in GENERIC_TITLES
    val albumMatch = q.album.isNotEmpty() && c.album.isNotEmpty() && titleSimilarity(q.album, c.album) >= 0.85
    if (generic && !albumMatch) c.reasons.add("generic title needs a matching album")
    val candMarkers = versionMarkers(c.title)
    val queryMarkers = versionMarkers(bestTitle)
    val extra = (candMarkers - queryMarkers) + (queryMarkers - candMarkers)
    if ("instrumental" in candMarkers - queryMarkers) c.reasons.add("instrumental/karaoke version")
    val versions = extra - "instrumental"
    var score = 0.5 * t + 0.35 * a - 0.12 * versions.size
    if (versions.isNotEmpty()) c.reasons.add("different version (${versions.sorted().joinToString(", ")})")
    val delta = c.delta
    if (delta == null) {
        score += 0.04
    } else {
        val (syncedTol, plainTol, hardTol) = tolerances(q.duration!!)
        // An exact title+artist with a very different length is usually an extended or
        // radio edit with the same words: plain lyrics stay usable (synced ones are
        // demoted later). Anything less exact is a different song.
        val exact = t >= 0.99 && a >= 0.95 && extra.isEmpty() && !generic
        if (delta > hardTol && !exact) c.reasons.add("duration ${fmtTime(c.duration)} vs ${fmtTime(q.duration)}")
        score += when {
            delta <= 2 -> 0.15
            delta <= syncedTol -> 0.12
            delta <= plainTol -> 0.06
            else -> 0.0
        }
    }
    if (albumMatch) score += 0.03
    c.score = score
    val hard = c.reasons.any { !it.startsWith("different version") }
    c.ok = !hard && score >= ACCEPT_MIN
    if (c.ok) c.reasons.clear() else if (!hard) c.reasons.add("score too low (${pyFixed(score, 2)})")
    return c.ok
}

/**
 * Validate and normalize the candidate's lyrics; demote synced to plain when the
 * timing can't be trusted. Returns whether usable lyrics remain.
 */
fun prepareText(q: Query, c: Candidate): Boolean {
    if (c.instrumental) {
        c.synced = null
        c.plain = null
        return confirmInstrumental(q, c)
    }
    c.synced?.let { raw ->
        if (!isSynced(normalizeSynced(raw))) {
            c.plain = c.plain ?: raw
            c.synced = null
        }
    }
    c.synced?.let { raw ->
        val synced = normalizeSynced(raw)
        var reason = checkSynced(synced, q.duration)
        val delta = c.delta
        if (reason == null && delta != null && q.duration != null && delta > tolerances(q.duration).first) {
            reason = "recording length differs by ${Math.rint(delta).toLong()}s"
        }
        if (reason != null) {
            c.reasons.add("synced rejected: $reason")
            c.plain = c.plain ?: syncedToPlain(synced)
            c.synced = null
        } else {
            c.synced = synced
        }
    }
    c.plain?.let { raw ->
        val plain = normalizePlain(raw)
        val reason = checkPlain(plain)
        if (reason == "instrumental") {
            c.instrumental = true
            c.plain = null
            return confirmInstrumental(q, c)
        }
        if (reason != null) {
            c.reasons.add("lyrics rejected: $reason")
            c.plain = null
        } else {
            c.plain = plain
        }
    }
    if (c.text.isNotEmpty() && q.titles.take(1).any { scriptMismatch(it, c.text) }) {
        c.reasons.add("lyrics are in another script (translation?)")
        c.synced = null
        c.plain = null
    }
    if (c.kind == null) c.ok = false
    return c.ok
}

/**
 * An "instrumental" flag only counts for the same recording: same length, an exact title and
 * artist, and not from an instrumental/karaoke release of a sung track.
 */
private fun confirmInstrumental(q: Query, c: Candidate): Boolean {
    val delta = c.delta
    if (delta == null || delta > tolerances(q.duration!!).first) {
        c.ok = false
        c.reasons.add("marked instrumental, but for a different recording")
    } else if (!scoreCandidate(q, c, strict = true)) {
        c.reasons.add("marked instrumental, but the title/artist match is not exact")
    } else if (NO_VOCALS.containsMatchIn(fold(c.album)) && (listOf(q.album) + q.titles).none { NO_VOCALS.containsMatchIn(fold(it)) }) {
        c.ok = false
        c.reasons.add("marked instrumental, but on an instrumental release (${c.album})")
    }
    return c.ok
}

private val RANK = compareBy<Candidate>({ it.ok }, { it.kind == LyricsKind.SYNCED },
    { it.kind == LyricsKind.INSTRUMENTAL }, { it.score })

private fun goodEnough(cands: List<Candidate>) =
    cands.any { it.ok && (it.kind == LyricsKind.SYNCED || it.kind == LyricsKind.INSTRUMENTAL) }

class LyricsFinder(private val http: Http, private val log: (String) -> Unit = {}) {

    fun lrclib(q: Query, budget: Int = 4): List<Candidate> {
        val cands = ArrayList<Candidate>()
        val seen = HashSet<Any?>()
        fun add(items: List<Any?>) {
            for (it in items) {
                if (it !is org.json.JSONObject) continue
                val id = it.raw("id")
                if (id in seen) continue
                seen.add(id)
                val c = Candidate("lrclib", it.str("artistName"), it.str("trackName"), it.str("albumName"),
                    num(it.raw("duration")), it.str("syncedLyrics").ifEmpty { null }, it.str("plainLyrics").ifEmpty { null },
                    it.bool("instrumental"), "https://lrclib.net/api/get/${id ?: "None"}")
                if (scoreCandidate(q, c)) prepareText(q, c)
                cands.add(c)
            }
        }
        fun asList(v: Any?): List<Any?> = (v as? org.json.JSONArray).items()
        var made = 0
        if (q.album.isNotEmpty() && q.duration != null && q.pairs.isNotEmpty()) {
            val (a, t) = q.pairs[0]
            val one = http.json(LRCLIB_GET, "artist_name" to a, "track_name" to t, "album_name" to q.album,
                "duration" to Math.rint(q.duration).toLong())
            add(listOf(one))
            made++
        }
        for ((a, t) in q.pairs) {
            if (goodEnough(cands) || made >= budget) break
            add(asList(http.json(LRCLIB_SEARCH, "track_name" to t, "artist_name" to a)))
            made++
            if (cands.none { it.ok } && made < budget) {
                add(asList(http.json(LRCLIB_SEARCH, "q" to "$a $t")))
                made++
            }
        }
        return cands
    }

    fun netease(q: Query, budget: Int = 2): List<Candidate> {
        val cands = ArrayList<Candidate>()
        val seen = HashSet<Any?>()
        for ((a, t) in q.pairs.take(budget)) {
            val data = http.json(NETEASE_SEARCH, "s" to "$a $t", "type" to 1, "limit" to 10, "offset" to 0,
                headers = NETEASE_HEADERS)
            val songs = data.obj("result").arr("songs").items()
            val fresh = ArrayList<Candidate>()
            for (s in songs) {
                if (s !is org.json.JSONObject) continue
                val id = s.raw("id")
                if (id in seen) continue
                seen.add(id)
                val people = (s.arr("artists")?.takeIf { it.length() > 0 } ?: s.arr("ar")).objects()
                    .map { it.str("name") }.filter { it.isNotEmpty() }.joinToString(", ")
                val albumObj = s.obj("album")?.takeIf { it.length() > 0 } ?: s.obj("al")
                val duration = num(s.raw("duration").takeIf { truthy(it) } ?: s.raw("dt"))
                val c = Candidate("netease", people, s.str("name"), albumObj.str("name"),
                    duration?.let { it / 1000 }, url = "https://music.163.com/#/song?id=${id ?: "None"}", ref = id)
                scoreCandidate(q, c)
                cands.add(c)
                if (c.ok) fresh.add(c)
            }
            for (c in fresh.sortedByDescending { it.score }.take(2)) {
                val lyric = http.json(NETEASE_LYRIC, "id" to (c.ref ?: "None"), "lv" to 1, headers = NETEASE_HEADERS)
                val text = lyric.obj("lrc").str("lyric")
                if (isSynced(normalizeSynced(text))) c.synced = text else c.plain = text.ifEmpty { null }
                if (text.isBlank()) {
                    c.ok = false
                    c.reasons.add("no lyrics on NetEase")
                    continue
                }
                prepareText(q, c)
                if (c.ok && (c.kind == LyricsKind.SYNCED || c.kind == LyricsKind.INSTRUMENTAL)) return cands
            }
        }
        return cands
    }

    fun genius(q: Query, budget: Int = 2): List<Candidate> {
        val cands = ArrayList<Candidate>()
        val seen = HashSet<Any?>()
        for ((a, t) in q.pairs.take(budget)) {
            val data = http.json(GENIUS_SEARCH, "q" to "$a $t", "per_page" to 5, headers = GENIUS_HEADERS)
            val sections = data.obj("response").arr("sections").objects()
            val fresh = ArrayList<Candidate>()
            for (sec in sections) {
                for (hit in sec.arr("hits").objects()) {
                    val r = hit.obj("result") ?: org.json.JSONObject()
                    val type = hit.raw("type")?.toString() ?: "song"
                    val id = r.raw("id")
                    if (type != "song" || id in seen) continue
                    seen.add(id)
                    val primary = r.obj("primary_artist").str("name")
                    val c = Candidate("genius", primary.ifEmpty { r.str("artist_names") }, r.str("title"),
                        url = r.str("url"), artistAlt = r.str("artist_names"))
                    cands.add(c)
                    val state = r.raw("lyrics_state")
                    when {
                        GENIUS_ACCOUNT.containsMatchIn(fold(primary)) || GENIUS_NOT_SONG.containsMatchIn(fold(c.title)) ->
                            c.reasons.add("translation/non-song page")
                        r.bool("instrumental") -> c.reasons.add("marked instrumental on Genius")
                        state != null && state != "complete" -> c.reasons.add("lyrics incomplete on Genius")
                        scoreCandidate(q, c, strict = true) && c.url.isNotEmpty() -> fresh.add(c)
                    }
                }
            }
            for (c in fresh.sortedByDescending { it.score }.take(2)) {
                val page = http.get(c.url, emptyList(), GENIUS_HEADERS)
                c.plain = page?.let { parseGeniusHtml(it.text) } ?: ""
                if (c.plain.isNullOrEmpty()) {
                    c.ok = false
                    c.reasons.add("could not read lyrics page")
                    continue
                }
                if (prepareText(q, c)) return cands
            }
        }
        return cands
    }

    private fun summary(name: String, cands: List<Candidate>): String {
        val good = cands.filter { it.ok }.sortedWith(RANK.reversed())
        if (good.isNotEmpty()) {
            val c = good[0]
            return "[lyrics] $name: ${c.describe()} ${c.kind?.name?.lowercase()}, score ${pyFixed(c.score, 2)}"
        }
        val near = cands.filter { it.reasons.isNotEmpty() }.sortedByDescending { it.score }.take(3)
        val why = near.joinToString("; ") { "${it.artist} - ${it.title}: ${it.reasons[0]}" }
        return "[lyrics] $name: no match" + if (why.isNotEmpty()) " ($why)" else ""
    }

    private val sources: List<Pair<String, (Query) -> List<Candidate>>> =
        listOf("lrclib" to { q -> lrclib(q) }, "netease" to { q -> netease(q) }, "genius" to { q -> genius(q) })

    /**
     * Best verified lyrics for a track, or null. Sources are tried in order and the search
     * stops at the first verified synced result. Plain lyrics are only returned when no source
     * has synced ones, and never when [syncedOnly] is set. An instrumental verdict is only
     * returned when every source was asked and none has lyrics for the track; when they
     * disagree, nothing is returned.
     */
    fun find(
        artists: List<String?>, titles: List<String?>, album: String? = "", duration: Double? = null,
        syncedOnly: Boolean = false,
    ): Candidate? {
        val q = makeQuery(artists, titles, album, duration)
        if (q.pairs.isEmpty()) {
            log("[lyrics] skipped: need both an artist and a title to verify matches")
            return null
        }
        var bestPlain: Candidate? = null
        var instrumental: Candidate? = null
        var sung: Candidate? = null
        for ((name, source) in sources) {
            if (name == "genius" && (syncedOnly || bestPlain != null) && instrumental == null) continue
            val cands = source(q)
            log(summary(name, cands))
            val good = cands.filter { it.ok }.sortedWith(RANK.reversed())
            val top = good.firstOrNull { it.kind != LyricsKind.INSTRUMENTAL }
            instrumental = instrumental ?: good.firstOrNull { it.kind == LyricsKind.INSTRUMENTAL }
            sung = sung ?: top
            if (instrumental != null && sung != null) {
                log("[lyrics] ${instrumental.source} marks it instrumental but ${sung.source} has lyrics: using neither")
                return null
            }
            if (top == null) continue
            if (top.kind == LyricsKind.SYNCED) return top
            if (!syncedOnly && (bestPlain == null || top.score > bestPlain.score)) bestPlain = top
        }
        return instrumental ?: bestPlain
    }

    /** Every candidate from every source, best first (for the manual lyrics finder). */
    fun searchAll(artists: List<String?>, titles: List<String?>, album: String? = "", duration: Double? = null): List<Candidate> {
        val q = makeQuery(artists, titles, album, duration)
        if (q.pairs.isEmpty()) return emptyList()
        return sources.flatMap { it.second(q) }.sortedWith(RANK.reversed())
    }
}

private val GENIUS_ACCOUNT = rx("^genius$WE")
private val GENIUS_NOT_SONG = rx(
    "$WB(?:translations?|перевод[$W]*|traduc[$W]*|übersetzung[$W]*|romaniz[$W]*|" +
        "tracklist|track list|album art[$W]*|liner notes|booklet|credits|setlist|interview)$WE"
)
