package com.musicsync.autotag

import org.json.JSONObject
import java.util.Locale

/*
 * Original-release lookup and cover art (port of the music-sync tagger's bot.py):
 * MusicBrainz recording -> earliest proper release group, then cover art from the
 * Cover Art Archive or the iTunes/Deezer stores with the same title/artist checks.
 */

const val MB_ROOT = "https://musicbrainz.org/ws/2/"
const val CAA_ROOT = "https://coverartarchive.org/release-group/"
const val ITUNES_SEARCH = "https://itunes.apple.com/search"
const val DEEZER_ALBUM_SEARCH = "https://api.deezer.com/search/album"
const val DEEZER_SEARCH = "https://api.deezer.com/search"
private val MB_HEADERS = mapOf("Accept" to "application/json")

data class Release(
    val album: String,
    val year: Int?,
    val releaseGroupId: String?,
    val releaseId: String?,
    val albumArtist: String?,
    val trackNumber: Int?,
    val trackTotal: Int?,
    val discNumber: Int?,
    val isSoundtrack: Boolean,
)

/** [album]: the release the art belongs to, when known (a store hit can be a compilation). */
class Cover(val data: ByteArray, val mime: String, val width: Int, val height: Int, val source: String, val album: String? = null) {
    companion object {
        /** The album's other tracks share this cover (the app finds it; like the Pi's per-album cover cache). */
        const val ALBUM_TRACKS = "album"

        fun of(data: ByteArray, source: String, album: String? = null): Cover? =
            imageInfo(data)?.let { Cover(data, it.mime, it.width, it.height, source, album) }
    }
}

internal fun lucene(text: String) = text.replace("\\", "\\\\").replace("\"", "\\\"")

private val ALBUM_NOISE = rx(
    "[(\\[]$DOT*?(remaster|deluxe|expanded|bonus|special|edition|version|anniversary|original|movie|soundtrack|" +
        "sound track|ost|live)$DOT*?[)\\]]", ignoreCase = true
)
private val ALBUM_OST = rx("$WB(the original movie sound track|original motion picture soundtrack)$WE", ignoreCase = true)

private val WORD_RUN = Regex("[\\p{L}\\p{N}]+")

internal fun cleanAlbumName(name: String): String = compact(ALBUM_OST.replace(ALBUM_NOISE.replace(name, ""), ""))

/** Whether two album names are the same release ("Second Album (2011 Remaster)" is "Second Album"). */
fun sameAlbum(a: String, b: String): Boolean {
    val ca = cleanAlbumName(a)
    val cb = cleanAlbumName(b)
    return ca.isNotEmpty() && cb.isNotEmpty() && ratio(ca, cb) >= ALBUM_TAG_MATCH
}

internal fun isCloseMatch(a: String, b: String, threshold: Double = 0.82): Boolean {
    val na = compact(a)
    val nb = compact(b)
    return na.isNotEmpty() && nb.isNotEmpty() && ratio(na, nb) >= threshold
}

internal fun isValidArtist(fetched: String, target: String): Boolean {
    if (compact(fetched).isEmpty() || compact(target).isEmpty()) return false
    if ("various" in fold(fetched)) return true
    return artistSimilarity(target, fetched) >= 0.8
}

internal fun isSameTitle(fetched: String?, titles: List<String?>): Boolean =
    titles.any { !it.isNullOrEmpty() && titleSimilarity(it, fetched ?: "") >= 0.85 }

private val BAD_ALBUM_KEYWORDS = listOf("compilation", "greatest", "essential", "anthology", "best of", "ultimate",
    "collection", "the hits", "number ones", "playlist", "karaoke", "tribute", "the very best", "remix")

internal fun badKeywordPenalty(album: String, targetAlbum: String?): Double {
    val a = album.lowercase(Locale.ROOT)
    if (targetAlbum != null) {
        val t = targetAlbum.lowercase(Locale.ROOT)
        return if (BAD_ALBUM_KEYWORDS.any { it in a && it !in t }) 1.0 else 0.0
    }
    return if (BAD_ALBUM_KEYWORDS.any { it in a }) 1.0 else 0.0
}

/** Releases of one recording differ by seconds; 25% let a 7:40 live take match the 6:00 studio one. */
private fun sameRecordingLength(rec: JSONObject, duration: Double?): Boolean {
    val length = num(rec.raw("length"))
    if (duration == null || duration == 0.0 || length == null) return true
    return Math.abs(length / 1000 - duration) <= maxOf(15.0, 0.1 * duration)
}

private val LIVE_RG_TITLE = rx("$WB(live|concert|tour|bbc|broadcast|session)$WE|${WB}[12][0-9]{3}-[01][0-9]-[0-3][0-9]$WE")
private val LIVE_TRACK_TITLE = rx("[(\\[][^)\\]]*${WB}live$WE|[$SP][-–—][$SP]*live$WE", ignoreCase = true)
private val LIVE_ALBUM = rx("$WB(live|concert|unplugged)$WE", ignoreCase = true)
private val LIVE_WORD = rx("${WB}live$WE")
private val BAD_TITLE_WORDS = listOf("collection", "greatest", "best of", "anthology", "essential", "ultimate", "hits",
    "playlist", "tribute", "karaoke", "box set").map { rx("$WB${Regex.escape(it)}$WE") }
private val SKIP_TYPES = setOf("Remix", "Mixtape/Street", "Interview", "Demo", "DJ-mix")
/** "Mercury: Iron Harbor Live" must not match "..., Part One" (0.86). */
private const val ALBUM_TAG_MATCH = 0.9

internal class Entry(
    val priority: Int, val year: Int, val official: Boolean, val original: Boolean, val live: Boolean, val release: Release,
)

/** MusicBrainz names concert recordings "live, 1986-04-26: Venue, City". */
private fun isLiveRecording(rec: JSONObject?) = LIVE_WORD.containsMatchIn(rec.str("disambiguation").lowercase(Locale.ROOT))

private fun credit(obj: JSONObject?): String? {
    val names = obj.arr("artist-credit").objects()
    if (names.isEmpty()) return null
    return names.joinToString("") { it.str("name").ifEmpty { it.obj("artist").str("name") } + it.str("joinphrase") }
        .trim().ifEmpty { null }
}

private fun trackInfo(release: JSONObject, recordingId: String?): Triple<Int?, Int?, Int?> {
    for (medium in release.arr("media").objects()) {
        val tracks = (medium.arr("track") ?: medium.arr("tracks")).objects()
        val track = tracks.firstOrNull { recordingId == null || it.obj("recording").str("id") == recordingId || tracks.size == 1 }
            ?: continue
        val number = track.str("number").toIntOrNull() ?: track.raw("position")?.toString()?.toIntOrNull()
        val total = medium.raw("track-count")?.toString()?.toIntOrNull()
        val disc = medium.raw("position")?.toString()?.toIntOrNull()
        return Triple(number, total, disc)
    }
    return Triple(null, null, null)
}

class ReleaseLookup(
    private val http: Http,
    private val log: (String) -> Unit = {},
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    private var lastMbRequest = 0L

    /** MusicBrainz asks for at most one request per second per client. */
    private fun mb(path: String, vararg params: Pair<String, Any>): JSONObject? {
        synchronized(ReleaseLookup::class.java) {
            val wait = lastMbRequest + 1100 - now()
            if (wait > 0) sleep(wait)
            lastMbRequest = now()
        }
        return http.json(MB_ROOT + path, *params, "fmt" to "json", headers = MB_HEADERS) as? JSONObject
    }

    /** The release groups a recording came out on, with what picking its original needs. */
    internal fun releaseEntries(rec: JSONObject?): List<Entry> {
        val out = ArrayList<Entry>()
        val recordingId = rec.str("id").ifEmpty { null }
        val recordingCredit = credit(rec)
        for (rel in rec.arr("releases").objects()) {
            val rg = rel.obj("release-group")?.takeIf { it.length() > 0 } ?: continue
            val rgTitle = rg.str("title").ifEmpty { rel.str("title") }
            if (rgTitle.isEmpty()) continue
            val types = rg.arr("secondary-types").items().map { it.toString() }
            var priority = when (rg.str("primary-type")) {
                "Album" -> if ("Live" in types) 2 else if ("Soundtrack" in types) 1 else 0
                "EP" -> 3
                "Single" -> 4
                else -> 5
            }
            val lower = rgTitle.lowercase(Locale.ROOT)
            // Only the type marks a concert: titles like "Tour de Force" are studio albums too.
            val live = "Live" in types || isLiveRecording(rec)
            if (live || LIVE_RG_TITLE.containsMatchIn(lower)) priority = maxOf(priority, 2)
            if (BAD_TITLE_WORDS.any { it.containsMatchIn(lower) } && "fever" !in lower) priority += 5
            val date = rg.str("first-release-date").ifEmpty { rel.str("date") }.ifEmpty { "9999" }
            val year = date.take(4).takeIf { y -> y.isNotEmpty() && y.all { it.isDigit() } }?.toInt() ?: 9999
            val (track, total, disc) = trackInfo(rel, recordingId)
            out.add(Entry(
                priority, year,
                // Bootlegs, promos, pseudo-releases and releases without a status are never picked.
                official = rel.str("status") == "Official",
                original = !("Compilation" in types && "Soundtrack" !in types) && types.none { it in SKIP_TYPES },
                live = live,
                release = Release(
                    album = rgTitle,
                    year = year.takeIf { it != 9999 },
                    releaseGroupId = rg.str("id").ifEmpty { null },
                    releaseId = rel.str("id").ifEmpty { null },
                    albumArtist = credit(rel) ?: recordingCredit,
                    trackNumber = track,
                    trackTotal = total,
                    discNumber = disc,
                    isSoundtrack = "Soundtrack" in types,
                ),
            ))
        }
        return out
    }

    /**
     * The official release a recording first came out on, or null when that can't be told
     * safely. A track whose album tag is a real release of the song stays there unless that's a
     * compilation. A live track is never moved: other releases of the song are the studio
     * version or other concerts.
     */
    fun originalRelease(
        artist: String, title: String, mbTrackId: String? = null, duration: Double? = null,
        altTitles: List<String> = emptyList(), album: String? = null,
    ): Release? = try {
        var live = (listOf(title) + altTitles).any { LIVE_TRACK_TITLE.containsMatchIn(it) } ||
            LIVE_ALBUM.containsMatchIn(album ?: "")
        var matched: List<Entry> = emptyList()
        if (!mbTrackId.isNullOrBlank()) {
            val rec = mb("recording/${mbTrackId.trim()}", "inc" to "releases+release-groups+media+artist-credits")
            matched = releaseEntries(rec)
            live = live || isLiveRecording(rec)
        }
        val found = ArrayList<Entry>()
        if (originals(matched, live).isEmpty() || (!album.isNullOrEmpty() && albumTagEntries(matched, album).isEmpty())) {
            val query = "artist:\"${lucene(artist)}\" AND recording:\"${lucene(title)}\""
            val data = mb("recording/", "query" to query, "limit" to 100)
            for (rec in data.arr("recordings").objects()) {
                if ((rec.raw("score")?.toString()?.toIntOrNull() ?: 0) < 70) continue
                // Lucene scores phrase hits like "Hello Goodbye" for "Hello"; the earliest-year
                // pick below makes such strays win, so verify first.
                if (!isSameTitle(rec.str("title"), listOf(title) + altTitles)) continue
                if (!sameRecordingLength(rec, duration)) continue
                found += releaseEntries(rec)
            }
        }
        pickOriginal(matched, found, album, live)
    } catch (e: Exception) {
        log("[mb] lookup failed: $e")
        null
    }

    /**
     * (artist, title) as MusicBrainz credits them, for a file whose tags lack them, from the artist
     * and title its filename names. On the Pi, beets' fromfilename pass does this. A word search
     * (the filename may carry junk like "0AB41 Owen Marsh and the Tides"), kept only when the
     * recording's title is the filename's, its artist is named in the filename and the length agrees.
     */
    fun identifyFromFilename(artist: String, title: String, duration: Double?): Pair<String, String>? = try {
        fun words(text: String) = WORD_RUN.findAll(text).joinToString(" ") { it.value }
        val artistWords = words(artist)
        val titleWords = words(title)
        if (artistWords.isEmpty() || titleWords.isEmpty()) {
            null
        } else {
            val data = mb("recording/", "query" to "recording:($titleWords) AND artist:($artistWords)", "limit" to 25)
            val named = compact(artist)
            if (data == null) log("[filename] MusicBrainz didn't answer (busy?): try again later")
            data.arr("recordings").objects().firstNotNullOfOrNull { rec ->
                val credited = credit(rec) ?: return@firstNotNullOfOrNull null
                val inName = compact(credited).let { it.length >= 3 && it in named } || isValidArtist(credited, artist)
                val ok = (rec.raw("score")?.toString()?.toIntOrNull() ?: 0) >= 70 && isSameTitle(rec.str("title"), listOf(title)) &&
                    inName && duration != null && num(rec.raw("length")) != null && sameRecordingLength(rec, duration)
                if (ok) sanitizeQuotes(credited) to sanitizeQuotes(rec.str("title")) else null
            }.also { if (it == null && data != null) log("[filename] MusicBrainz has no recording of \"$artist - $title\" at this length") }
        }
    } catch (e: Exception) {
        log("[filename] lookup failed: $e")
        null
    }

    /** Top genres of a release group, best first ("Synth-pop", "New wave"). */
    fun genres(releaseGroupId: String, limit: Int = 2): List<String> {
        val data = mb("release-group/$releaseGroupId", "inc" to "genres") ?: return emptyList()
        return data.arr("genres").objects()
            .sortedByDescending { num(it.raw("count")) ?: 0.0 }
            .map { it.str("name") }.filter { it.isNotEmpty() }
            .take(limit)
            .map { g -> g.replaceFirstChar { it.titlecase(Locale.ROOT) } }
    }

    private val bandcampCache = HashMap<String, Any>()

    /** Answers are reused for this lookup's lifetime (one batch run); failed requests (null) are retried. */
    private fun <T : Any> bandcampCached(key: String, fetch: () -> T?): T? {
        synchronized(bandcampCache) {
            @Suppress("UNCHECKED_CAST")
            (bandcampCache[key] as T?)?.let { return it }
        }
        val value = fetch() ?: return null
        synchronized(bandcampCache) { bandcampCache[key] = value }
        return value
    }

    private fun bandcampSites(artist: String): List<String>? = bandcampCached("sites:" + fold(artist)) {
        val data = mb("artist/", "query" to "artist:\"${lucene(artist)}\"", "limit" to 5) ?: return@bandcampCached null
        val found = data.arr("artists").objects().filter {
            it.str("id").isNotEmpty() && (it.raw("score")?.toString()?.toIntOrNull() ?: 0) >= 90 && isValidArtist(it.str("name"), artist)
        }
        val sites = ArrayList<String>()
        for (a in found.take(2)) {
            val rel = mb("artist/${a.str("id")}", "inc" to "url-rels") ?: return@bandcampCached null
            for (link in rel.arr("relations").objects()) {
                val url = link.obj("url").str("resource")
                if (link.str("type") == "bandcamp" && isBandcampSite(url)) sites.add(url.trimEnd('/'))
            }
        }
        sites
    }

    /**
     * The track on the artist's Bandcamp album the album tag names, for albums MusicBrainz
     * doesn't list; null unless the album has the track at the same length.
     */
    fun bandcamp(artist: String, title: String, album: String?, duration: Double?, altTitles: List<String> = emptyList()): BandcampRelease? {
        val target = cleanAlbumName(album ?: "")
        if (artist.isBlank() || title.isBlank() || target.isEmpty() || duration == null || duration <= 0) return null
        val titles = listOf<String?>(title) + altTitles
        return try {
            for (site in bandcampSites(artist).orEmpty()) {
                val albums = bandcampCached("albums:$site") { http.get("$site/music")?.let { bandcampAlbums(site, it.text) } }
                for ((name, url) in albums.orEmpty()) {
                    if (ratio(cleanAlbumName(name), target) < 0.9) continue
                    val data = bandcampCached("album:$url") { http.get(url)?.let { bandcampAlbum(it.text) } } ?: continue
                    if (!isValidArtist(data.artist, artist)) continue
                    for ((trackTitle, length, number) in data.tracks) {
                        if (isSameTitle(trackTitle, titles) && length != null && Math.abs(length - duration) <= BANDCAMP_DURATION_TOLERANCE) {
                            return BandcampRelease(data.album, data.date, number, data.tracks.size, url)
                        }
                    }
                }
            }
            null
        } catch (e: Exception) {
            log("[bandcamp] lookup failed: $e")
            null
        }
    }

    private fun download(url: String, source: String, album: String? = null): Cover? {
        val data = http.get(url, emptyList(), emptyMap())?.body ?: return null
        return Cover.of(data, source, album)
    }

    /** Front cover of the exact release group, if it is roughly square ([ratios] of width to height). */
    fun caaFront(releaseGroupId: String, album: String? = null, ratios: ClosedFloatingPointRange<Double> = 0.9..1.1): Cover? {
        for (size in listOf("1200", "500")) {
            val cover = download("$CAA_ROOT$releaseGroupId/front-$size", "coverartarchive", album) ?: continue
            return cover.takeIf { it.height > 0 && it.width.toDouble() / it.height in ratios }
        }
        return null
    }

    private class StoreHit(val album: String, val artUrl: String, val source: String) {
        var score = 0.0
    }

    private fun storeHits(
        url: String, params: Array<Pair<String, Any>>, key: String, source: String, pick: (JSONObject) -> StoreHit?,
    ): List<StoreHit> {
        val data = http.json(url, *params) as? JSONObject ?: return emptyList()
        return data.arr(key).objects().mapNotNull {
            try {
                pick(it)?.takeIf { hit -> hit.artUrl.isNotEmpty() }
            } catch (_: Exception) {
                null
            }
        }.map { StoreHit(it.album, it.artUrl, source) }
    }

    private fun itunesArt(item: JSONObject) = item.str("artworkUrl100").replace("100x100bb", "1200x1200bb")
    private fun deezerArt(album: JSONObject?) = album.str("cover_xl").ifEmpty { album.str("cover_big") }.ifEmpty { album.str("cover") }

    /**
     * Cover art for the track: the stores' exact album match, else the original release
     * group's own front cover, else the best verified store hit.
     */
    fun cover(artist: String, title: String, release: Release?, altTitles: List<String> = emptyList()): Cover? {
        if (artist.isBlank() || title.isBlank()) return null
        val target = release?.album
        val titles = listOf<String?>(title) + altTitles
        val hits = ArrayList<StoreHit>()
        if (target != null) {
            val targetClean = cleanAlbumName(target)
            fun albumHit(album: String, albumArtist: String, art: String, source: String) =
                if (isCloseMatch(cleanAlbumName(album), targetClean, 0.75) && isValidArtist(albumArtist, artist)) StoreHit(album, art, source) else null
            hits += storeHits(ITUNES_SEARCH, arrayOf("term" to "$artist $target", "entity" to "album", "limit" to 10), "results", "itunes") {
                albumHit(it.str("collectionName"), it.str("artistName"), itunesArt(it), "itunes")
            }
            hits += storeHits(DEEZER_ALBUM_SEARCH, arrayOf("q" to "$artist $target"), "data", "deezer") {
                albumHit(it.str("title"), it.obj("artist").str("name"), deezerArt(it), "deezer")
            }
        }
        fun songHit(songTitle: String, songArtist: String, album: String, art: String, source: String) =
            if (isValidArtist(songArtist, artist) && isSameTitle(songTitle, titles)) StoreHit(album, art, source) else null
        // Song searches can only tie an exact album hit, and ties keep album hits first.
        val exactAlbumHit = target != null && hits.any {
            cleanAlbumName(it.album) == cleanAlbumName(target) && badKeywordPenalty(it.album, target) == 0.0
        }
        if (!exactAlbumHit) {
            hits += storeHits(ITUNES_SEARCH, arrayOf("term" to "$artist $title", "entity" to "song", "limit" to 30), "results", "itunes") {
                songHit(it.str("trackName"), it.str("artistName"), it.str("collectionName"), itunesArt(it), "itunes")
            }
            hits += storeHits(DEEZER_SEARCH, arrayOf("q" to "artist:\"$artist\" track:\"$title\""), "data", "deezer") {
                songHit(it.str("title"), it.obj("artist").str("name"), it.obj("album").str("title"), deezerArt(it.obj("album")), "deezer")
            }
        }
        for (h in hits) {
            val sim = if (target != null) ratio(cleanAlbumName(h.album), cleanAlbumName(target)) else 0.5
            h.score = sim - badKeywordPenalty(h.album, target)
        }
        val best = hits.sortedByDescending { it.score }.firstOrNull()?.takeIf { it.score >= (if (target != null) 0.70 else 0.0) }
        // A fuzzy store match can be a sibling album's art; the exact release group's own
        // front cover is the safer choice when the stores aren't exact.
        val rg = release?.releaseGroupId
        var cover = if (rg != null && !(best != null && best.score >= 0.999)) caaFront(rg, release?.album) else null
        if (cover == null && best != null) cover = download(best.artUrl, best.source, best.album)
        // Last resort, like beets' fetchart on the Pi: the release group's own front even when it
        // isn't square (12 Evenings is 1200x1011 and the stores don't list it).
        if (cover == null && rg != null) cover = caaFront(rg, release?.album, 0.75..1.34)
        if (cover != null) log("[cover] ${cover.source} ${cover.width}x${cover.height}")
        return cover
    }
}

/** Official non-compilation releases; concerts only for a live track. */
internal fun originals(entries: List<Entry>, live: Boolean) = entries.filter { it.official && it.original && it.live == live }

/** The releases whose title is the album tag (best match only). */
internal fun albumTagEntries(entries: List<Entry>, album: String?): List<Entry> {
    val target = cleanAlbumName(album ?: "")
    if (target.isEmpty()) return emptyList()
    val scored = entries.map { ratio(cleanAlbumName(it.release.album), target) to it }
    val best = scored.maxOfOrNull { it.first } ?: 0.0
    return if (best >= ALBUM_TAG_MATCH) scored.filter { it.first == best }.map { it.second } else emptyList()
}

/** Earliest era (first release + 3 years), albums before EPs/singles, then by year. */
internal fun earliestOriginal(entries: List<Entry>): Entry? {
    if (entries.isEmpty()) return null
    val earliest = entries.minOf { it.year }
    return entries.filter { it.year <= earliest + 3 }.minWithOrNull(compareBy({ it.priority }, { it.year }))
}

internal fun pickOriginal(matched: List<Entry>, found: List<Entry>, album: String?, liveTrack: Boolean): Release? {
    var live = liveTrack
    val onAlbum = albumTagEntries(matched + found, album)
    if (onAlbum.isNotEmpty()) {
        val kept = onAlbum.filter { it.official && it.original }
        if (kept.isNotEmpty()) return earliestOriginal(kept)?.release
        if (onAlbum.none { it.official }) return null // a bootleg: never moved to, nor away from
        live = live || onAlbum.any { it.live } // an official compilation
    }
    if (live) return null
    return earliestOriginal(originals(matched, false).ifEmpty { originals(found, false) })?.release
}
