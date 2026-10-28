package com.musicsync.autotag

import org.json.JSONArray
import org.json.JSONObject

/*
 * Bandcamp (port of bot.py's bandcamp_release): albums MusicBrainz doesn't list are often on the
 * artist's own Bandcamp. Bandcamp's search page sits behind a browser check, so the artist's site
 * comes from MusicBrainz's URL relations; the album is the one the album tag names, and it only
 * counts when the track's title and length are on it. It gives the full release date and the
 * track count; its art isn't used (artists often replace old covers there).
 */

const val BANDCAMP_DURATION_TOLERANCE = 2.0 // seconds
private val BANDCAMP_SITE = Regex("^https://[a-z0-9-]+\\.bandcamp\\.com/?$")
private val BANDCAMP_LINK = Regex("<a href=\"(/album/[^\"?#]+)[^\"]*\"[^>]*>(?:(?!</a>)[\\s\\S])*?<p class=\"title\">\\s*([^<]+?)\\s*<")
private val TRALBUM = Regex("data-tralbum=\"([^\"]*)\"")
private val CLIENT_ITEMS = Regex("data-client-items=\"([^\"]*)\"")
private val BANDCAMP_DATE = Regex("(\\d{1,2}) ([A-Za-z]{3}) (\\d{4})")
private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

/** The track on a Bandcamp album: full release date (YYYY-MM-DD) and its place on the album. */
class BandcampRelease(val album: String, val date: String?, val trackNumber: Int?, val trackTotal: Int, val url: String)

internal class BandcampAlbum(val album: String, val artist: String, val date: String?, val tracks: List<Triple<String, Double?, Int?>>)

internal fun tralbum(page: String): JSONObject? {
    val m = TRALBUM.find(page) ?: return null
    return try {
        JSONObject(unescapeHtml(m.groupValues[1]))
    } catch (_: Exception) {
        null
    }
}

/** "26 May 2013 00:00:00 GMT" -> "2013-05-26". */
internal fun bandcampDate(text: String?): String? {
    val m = BANDCAMP_DATE.find(text ?: "") ?: return null
    val month = MONTHS.indexOf(m.groupValues[2].lowercase()) + 1
    if (month == 0) return null
    return "%s-%02d-%02d".format(m.groupValues[3], month, m.groupValues[1].toInt())
}

/** Album title -> page URL, from the artist's discography (or the album a one-release site shows). */
internal fun bandcampAlbums(site: String, page: String): Map<String, String>? {
    val albums = LinkedHashMap<String, String>()
    for (m in CLIENT_ITEMS.findAll(page)) {
        val items = try {
            JSONArray(unescapeHtml(m.groupValues[1]))
        } catch (_: Exception) {
            continue
        }
        for (item in items.objects()) {
            val url = item.str("page_url")
            if (url.startsWith("/album/") && item.str("type") == "album" && item.str("title").isNotEmpty()) {
                albums[item.str("title")] = site + url
            }
        }
    }
    for (m in BANDCAMP_LINK.findAll(page)) albums.putIfAbsent(unescapeHtml(m.groupValues[2]).trim(), site + m.groupValues[1])
    val single = tralbum(page)
    val url = single.str("url")
    if (single.str("item_type") == "album" && url.startsWith("$site/album/")) albums.putIfAbsent(single.obj("current").str("title"), url)
    // Nothing parsed: a changed or challenge page, so try again next time.
    return albums.ifEmpty { null }
}

internal fun bandcampAlbum(page: String): BandcampAlbum? {
    val data = tralbum(page) ?: return null
    val current = data.obj("current")
    return BandcampAlbum(
        album = current.str("title"),
        artist = data.str("artist"),
        date = bandcampDate(data.str("album_release_date").ifEmpty { current.str("release_date") }),
        tracks = data.arr("trackinfo").objects().map {
            Triple(it.str("title"), (it.raw("duration") as? Number)?.toDouble(), (it.raw("track_num") as? Int))
        },
    )
}

internal fun isBandcampSite(url: String) = BANDCAMP_SITE.containsMatchIn(url)
