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

class Cover(val data: ByteArray, val mime: String, val width: Int, val height: Int, val source: String)

internal fun lucene(text: String) = text.replace("\\", "\\\\").replace("\"", "\\\"")

private val ALBUM_NOISE = rx(
    "[(\\[]$DOT*?(remaster|deluxe|expanded|bonus|special|edition|version|anniversary|original|movie|soundtrack|" +
        "sound track|ost|live)$DOT*?[)\\]]", ignoreCase = true
)
private val ALBUM_OST = rx("$WB(the original movie sound track|original motion picture soundtrack)$WE", ignoreCase = true)

internal fun cleanAlbumName(name: String): String = compact(ALBUM_OST.replace(ALBUM_NOISE.replace(name, ""), ""))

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

private fun sameRecordingLength(rec: JSONObject, duration: Double?): Boolean {
    val length = num(rec.raw("length"))
    if (duration == null || duration == 0.0 || length == null) return true
    return Math.abs(length / 1000 - duration) <= maxOf(30.0, 0.25 * duration)
}

private val LIVE_TITLE = rx("$WB(live|concert|tour|bbc|broadcast|session)$WE")
private val DATE_TITLE = rx("${WB}[12][0-9]{3}-[01][0-9]-[0-3][0-9]$WE")
private val BAD_TITLE_WORDS = listOf("collection", "greatest", "best of", "anthology", "essential", "ultimate", "hits",
    "playlist", "tribute", "karaoke", "box set").map { rx("$WB${Regex.escape(it)}$WE") }
private val SKIP_TYPES = setOf("Remix", "Mixtape/Street", "Interview", "Demo", "DJ-mix")

private class Entry(val priority: Int, val year: Int, val release: Release)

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

    private fun parseReleases(releases: List<JSONObject>, recordingId: String?, recordingCredit: String?, out: MutableList<Entry>) {
        for (rel in releases) {
            val rg = rel.obj("release-group")?.takeIf { it.length() > 0 } ?: continue
            val rgTitle = rg.str("title").ifEmpty { rel.str("title") }
            if (rgTitle.isEmpty()) continue
            val types = rg.arr("secondary-types").items().map { it.toString() }
            if ("Compilation" in types && "Soundtrack" !in types) continue
            if (types.any { it in SKIP_TYPES }) continue
            var priority = when (rg.str("primary-type")) {
                "Album" -> if ("Live" in types) 2 else if ("Soundtrack" in types) 1 else 0
                "EP" -> 3
                "Single" -> 4
                else -> 5
            }
            val lower = rgTitle.lowercase(Locale.ROOT)
            if (LIVE_TITLE.containsMatchIn(lower) || DATE_TITLE.containsMatchIn(lower)) priority = maxOf(priority, 2)
            if (BAD_TITLE_WORDS.any { it.containsMatchIn(lower) } && "fever" !in lower) priority += 5
            val status = rel.str("status")
            if (status.isNotEmpty() && status != "Official" && status != "Promotion") priority += 5
            val date = rg.str("first-release-date").ifEmpty { rel.str("date") }.ifEmpty { "9999" }
            val year = date.take(4).takeIf { y -> y.isNotEmpty() && y.all { it.isDigit() } }?.toInt() ?: 9999
            val (track, total, disc) = trackInfo(rel, recordingId)
            out.add(Entry(priority, year, Release(
                album = rgTitle,
                year = year.takeIf { it != 9999 },
                releaseGroupId = rg.str("id").ifEmpty { null },
                releaseId = rel.str("id").ifEmpty { null },
                albumArtist = credit(rel) ?: recordingCredit,
                trackNumber = track,
                trackTotal = total,
                discNumber = disc,
                isSoundtrack = "Soundtrack" in types || priority == 1,
            )))
        }
    }

    /** The earliest proper album/EP/single the recording appeared on, or null. */
    fun originalRelease(
        artist: String, title: String, mbTrackId: String? = null, duration: Double? = null,
        altTitles: List<String> = emptyList(),
    ): Release? = try {
        val entries = ArrayList<Entry>()
        if (!mbTrackId.isNullOrBlank()) {
            val rec = mb("recording/${mbTrackId.trim()}", "inc" to "releases+release-groups+media+artist-credits")
            if (rec != null) parseReleases(rec.arr("releases").objects(), rec.str("id"), credit(rec), entries)
        }
        if (entries.isEmpty()) {
            val query = "artist:\"${lucene(artist)}\" AND recording:\"${lucene(title)}\""
            val data = mb("recording/", "query" to query, "limit" to 100)
            for (rec in data.arr("recordings").objects()) {
                if ((rec.raw("score")?.toString()?.toIntOrNull() ?: 0) < 70) continue
                // Lucene scores phrase hits like "Hello Goodbye" for "Hello"; the earliest-year
                // pick below makes such strays win, so verify first.
                if (!isSameTitle(rec.str("title"), listOf(title) + altTitles)) continue
                if (!sameRecordingLength(rec, duration)) continue
                parseReleases(rec.arr("releases").objects(), rec.str("id"), credit(rec), entries)
            }
        }
        if (entries.isEmpty()) {
            null
        } else {
            val earliest = entries.minOf { it.year }
            entries.sortedBy { it.year }.filter { it.year <= earliest + 3 }
                .sortedWith(compareBy({ it.priority }, { it.year })).first().release
        }
    } catch (e: Exception) {
        log("[mb] lookup failed: $e")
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

    private fun download(url: String, source: String): Cover? {
        val data = http.get(url, emptyList(), emptyMap())?.body ?: return null
        val info = imageInfo(data) ?: return null
        return Cover(data, info.mime, info.width, info.height, source)
    }

    /** Front cover of the exact release group, if it is roughly square. */
    fun caaFront(releaseGroupId: String): Cover? {
        for (size in listOf("1200", "500")) {
            val cover = download("$CAA_ROOT$releaseGroupId/front-$size", "coverartarchive") ?: continue
            return cover.takeIf { it.height > 0 && it.width.toDouble() / it.height in 0.9..1.1 }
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
        var cover = if (rg != null && !(best != null && best.score >= 0.999)) caaFront(rg) else null
        if (cover == null && best != null) cover = download(best.artUrl, best.source)
        if (cover != null) log("[cover] ${cover.source} ${cover.width}x${cover.height}")
        return cover
    }
}
