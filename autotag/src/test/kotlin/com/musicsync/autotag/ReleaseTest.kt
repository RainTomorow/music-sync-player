package com.musicsync.autotag

import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

fun png(w: Int, h: Int): ByteArray {
    val b = ByteArray(33)
    byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10).copyInto(b)
    b[11] = 13
    "IHDR".toByteArray().copyInto(b, 12)
    for ((off, v) in listOf(16 to w, 20 to h)) for (i in 0..3) b[off + i] = (v shr (24 - 8 * i)).toByte()
    return b
}

fun jpeg(w: Int, h: Int): ByteArray = byteArrayOf(
    0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 4, 0, 0,
    0xFF.toByte(), 0xC2.toByte(), 0, 11, 8, (h shr 8).toByte(), h.toByte(), (w shr 8).toByte(), w.toByte(), 3, 0, 0, 0,
)

private fun rg(id: String, title: String, date: String, type: String = "Album", vararg secondary: String) =
    json("id" to id, "title" to title, "first-release-date" to date, "primary-type" to type,
        "secondary-types" to jsonArray(*secondary))

private fun rel(id: String, group: JSONObject, status: String = "Official", track: String = "3", count: Int = 12, disc: Int = 1) =
    json("id" to id, "status" to status, "release-group" to group, "artist-credit" to jsonArray(json("name" to "Queen", "joinphrase" to "")),
        "media" to jsonArray(json("position" to disc, "track-count" to count, "track" to jsonArray(json("number" to track)))))

private fun recording(title: String, lengthMs: Int?, score: Int, vararg releases: JSONObject) =
    json("id" to "rec-$title", "title" to title, "score" to score, "length" to lengthMs, "releases" to jsonArray(*releases))

class ReleaseTest {
    private val noSleep = ArrayList<Long>()

    private fun lookup(web: FakeWeb) = ReleaseLookup(web, sleep = { noSleep.add(it) })

    private val searchResult = json("recordings" to jsonArray(
        recording("Bohemian Rhapsody", 355000, 100,
            rel("r-hits", rg("g-hits", "Greatest Hits", "1981", "Album", "Compilation")),
            rel("r-live", rg("g-live", "Live Killers", "1979", "Album", "Live")),
            rel("r-opera", rg("g-opera", "A Night at the Opera", "1975-11-21"), track = "11", count = 12),
            rel("r-single", rg("g-single", "Bohemian Rhapsody", "1975-10-31", "Single"), track = "1", count = 2)),
        recording("Bohemian Rhapsody (live)", 360000, 95, rel("r-x", rg("g-x", "Live at Wembley", "1974"))),
        recording("Bohemian Rhapsody", 600000, 90, rel("r-y", rg("g-y", "Extended", "1970"))),
    ))

    @Test
    fun earliestProperAlbumWins() {
        val web = FakeWeb(linkedMapOf(MB_ROOT to always(searchResult)))
        val r = lookup(web).originalRelease("Queen", "Bohemian Rhapsody", duration = 354.0)!!
        assertEquals("A Night at the Opera", r.album)
        assertEquals(1975, r.year)
        assertEquals(Triple(11, 12, 1), Triple(r.trackNumber, r.trackTotal, r.discNumber))
        assertEquals("Queen", r.albumArtist)
        assertEquals("g-opera", r.releaseGroupId)
        val query = web.calls.single().second["query"]
        assertEquals("artist:\"Queen\" AND recording:\"Bohemian Rhapsody\"", query)
    }

    @Test
    fun strayPhraseHitsAndOtherLengthsAreIgnored() {
        val data = json("recordings" to jsonArray(
            recording("Hello Goodbye", 210000, 100, rel("r1", rg("g1", "Magical Mystery Tour", "1967"))),
            recording("Hello", 600000, 100, rel("r2", rg("g2", "Long Mix", "1960"))),
            recording("Hello", 295000, 100, rel("r3", rg("g3", "25", "2015"))),
        ))
        val r = lookup(FakeWeb(linkedMapOf(MB_ROOT to always(data)))).originalRelease("Adele", "Hello", duration = 295.0)!!
        assertEquals("25", r.album)
    }

    @Test
    fun luceneQueryIsEscaped() {
        val web = FakeWeb(linkedMapOf(MB_ROOT to always(json("recordings" to jsonArray()))))
        assertNull(lookup(web).originalRelease("AC/DC \"x\"", "Back\\Slash"))
        assertEquals("artist:\"AC/DC \\\"x\\\"\" AND recording:\"Back\\\\Slash\"", web.calls.single().second["query"])
    }

    @Test
    fun requestsAreSpacedOutForMusicBrainz() {
        var clock = 10_000L
        val web = FakeWeb(linkedMapOf(MB_ROOT to always(json("recordings" to jsonArray()))))
        val l = ReleaseLookup(web, sleep = { noSleep.add(it); clock += it }, now = { clock })
        l.originalRelease("A", "B")
        l.originalRelease("A", "B")
        assertTrue(noSleep.isNotEmpty() && noSleep.last() >= 1000)
    }

    @Test
    fun genresBestFirst() {
        val web = FakeWeb(linkedMapOf(MB_ROOT to always(json("genres" to jsonArray(
            json("name" to "progressive rock", "count" to 3), json("name" to "rock", "count" to 9), json("name" to "opera", "count" to 1))))))
        assertEquals(listOf("Rock", "Progressive rock"), lookup(web).genres("g-opera"))
    }

    private val opera = Release("A Night at the Opera", 1975, "g-opera", "r-opera", "Queen", 11, 12, 1, false)

    @Test
    fun exactStoreAlbumBeatsCoverArtArchive() {
        val web = FakeWeb(linkedMapOf(
            ITUNES_SEARCH to { p -> if (p["entity"] == "album") json("results" to jsonArray(json("collectionName" to "A Night At The Opera",
                "artistName" to "Queen", "artworkUrl100" to "https://img/100x100bb.jpg"))) else json("results" to jsonArray()) },
            DEEZER_ALBUM_SEARCH to always(json("data" to jsonArray())),
            "https://img/1200x1200bb.jpg" to always(jpeg(1200, 1200)),
            CAA_ROOT to always(png(1000, 1000)),
        ))
        val c = lookup(web).cover("Queen", "Bohemian Rhapsody", opera)!!
        assertEquals("itunes" to "image/jpeg", c.source to c.mime)
        assertEquals(0, web.count(CAA_ROOT))
        assertEquals(0, web.count(DEEZER_SEARCH + "?"))
    }

    @Test
    fun fuzzyStoreMatchPrefersTheReleaseGroupsOwnCover() {
        val web = FakeWeb(linkedMapOf(
            ITUNES_SEARCH to always(json("results" to jsonArray(json("collectionName" to "A Night at the Opera Sessions",
                "trackName" to "Bohemian Rhapsody", "artistName" to "Queen", "artworkUrl100" to "https://img/100x100bb.jpg")))),
            DEEZER_ALBUM_SEARCH to always(json("data" to jsonArray())),
            DEEZER_SEARCH to always(json("data" to jsonArray())),
            "${CAA_ROOT}g-opera/front-1200" to always(png(1200, 1190)),
            "https://img/" to always(jpeg(600, 600)),
        ))
        val c = lookup(web).cover("Queen", "Bohemian Rhapsody", opera)!!
        assertEquals("coverartarchive" to 1200, c.source to c.width)
    }

    @Test
    fun remasterSuffixCountsAsTheSameAlbum() {
        val web = FakeWeb(linkedMapOf(
            ITUNES_SEARCH to always(json("results" to jsonArray(json("collectionName" to "A Night at the Opera (Deluxe Remaster)",
                "artistName" to "Queen", "artworkUrl100" to "https://img/100x100bb.jpg")))),
            "https://img/1200x1200bb.jpg" to always(jpeg(1200, 1200)),
        ))
        assertEquals("itunes", lookup(web).cover("Queen", "Bohemian Rhapsody", opera)!!.source)
        assertEquals(0, web.count(CAA_ROOT))
    }

    @Test
    fun nonSquareArchiveCoverFallsBackToTheStore() {
        val web = FakeWeb(linkedMapOf(
            ITUNES_SEARCH to always(json("results" to jsonArray(json("collectionName" to "A Night at the Opera Sessions",
                "trackName" to "Bohemian Rhapsody", "artistName" to "Queen", "artworkUrl100" to "https://img/100x100bb.jpg")))),
            "${CAA_ROOT}g-opera/front-1200" to always(jpeg(1200, 600)),
            "https://img/1200x1200bb.jpg" to always(jpeg(1200, 1200)),
        ))
        assertEquals("itunes", lookup(web).cover("Queen", "Bohemian Rhapsody", opera)!!.source)
    }

    @Test
    fun wrongArtistOrTitleNeverSuppliesTheCover() {
        val web = FakeWeb(linkedMapOf(
            ITUNES_SEARCH to always(json("results" to jsonArray(
                json("collectionName" to "Other", "trackName" to "Bohemian Rhapsody", "artistName" to "Panic! at the Disco", "artworkUrl100" to "https://img/a"),
                json("collectionName" to "Other", "trackName" to "Killer Queen", "artistName" to "Queen", "artworkUrl100" to "https://img/b")))),
            DEEZER_SEARCH to always("not json"),
            "https://img/" to always(jpeg(500, 500)),
        ))
        assertNull(lookup(web).cover("Queen", "Bohemian Rhapsody", null))
    }

    @Test
    fun imagesAreRecognisedByMagicBytes() {
        assertEquals(Triple("image/png", 640, 480), imageInfo(png(640, 480))!!.let { Triple(it.mime, it.width, it.height) })
        assertEquals(Triple("image/jpeg", 300, 200), imageInfo(jpeg(300, 200))!!.let { Triple(it.mime, it.width, it.height) })
        assertNull(imageInfo("<html>not an image</html>".toByteArray()))
    }

    @Test
    fun autoTaggerFillsOnlyMissingFieldsAndUpgradesPlainLyrics() {
        val synced = "[00:12.30]First line\n[00:15.00]Second line\n[00:19.80]Third line\n[05:30.00]Last line"
        val web = FakeWeb(linkedMapOf(
            "${MB_ROOT}recording/" to always(searchResult),
            "${MB_ROOT}release-group/" to always(json("genres" to jsonArray(json("name" to "rock", "count" to 5)))),
            ITUNES_SEARCH to always(json("results" to jsonArray())),
            DEEZER_ALBUM_SEARCH to always(json("data" to jsonArray())),
            DEEZER_SEARCH to always(json("data" to jsonArray())),
            CAA_ROOT to always(jpeg(1200, 1200)),
            LRCLIB_SEARCH to always(jsonArray(json("id" to 1, "artistName" to "Queen", "trackName" to "Bohemian Rhapsody",
                "albumName" to "A Night at the Opera", "duration" to 354.0, "syncedLyrics" to synced, "plainLyrics" to "x"))),
        ))
        val tagger = AutoTagger(web)
        val tags = TrackTags(title = "Bohemian Rhapsody", artist = "Queen", album = "Greatest Hits", genre = "",
            lyrics = "Is this the real life\nIs this just fantasy", duration = 354.0)
        val p = tagger.lookup(tags, AutoTagOptions(onlyMissing = true))
        assertEquals(setOf(Field.DATE, Field.ALBUM_ARTIST, Field.TRACK, Field.DISC, Field.GENRE, Field.LYRICS), p.values.keys)
        assertEquals("11/12", p.values[Field.TRACK])
        assertTrue(isSynced(p.values[Field.LYRICS]))
        assertNotNull(p.cover)

        val full = tagger.lookup(tags.copy(lyrics = synced, hasCover = true))
        assertEquals("A Night at the Opera", full.values[Field.ALBUM])
        assertNull(full.values[Field.LYRICS])
        assertEquals(mapOf(Field.ALBUM to "A Night at the Opera"), full.changes(tags.copy(date = "1975", albumArtist = "Queen",
            track = "11/12", disc = "1", genre = "Rock")))
    }

    @Test
    fun noArtistNoLookup() {
        val web = FakeWeb(linkedMapOf())
        val p = AutoTagger(web).lookup(TrackTags(title = "Song"))
        assertTrue(p.isEmpty && web.calls.isEmpty())
    }

    // Iron Harbor "Paper and Silver" as MusicBrainz lists it (trimmed); upstream bot.py tests.
    private fun mbRelease(album: String, date: String, status: String? = "Official", type: String = "Album",
                          vararg types: String, rgId: String? = null) =
        json("status" to status, "release-group" to json("id" to (rgId ?: "rg-$album"), "title" to album,
            "primary-type" to type, "secondary-types" to jsonArray(*types), "first-release-date" to date))

    private fun mbRecording(id: String, title: String, length: Int?, releases: List<JSONObject>, disambiguation: String = "") =
        json("id" to id, "score" to 100, "title" to title, "length" to length, "disambiguation" to disambiguation,
            "releases" to jsonArray(*releases.toTypedArray()))

    private val lisbon = mbRecording("cb75334c", "Paper and Silver", null,
        listOf(mbRelease("Brothers in Lisbon", "2005", "Bootleg", "Album", "Live", rgId = "rg-lisbon")),
        "live, 1986-04-26: Coliseum, Lisbon, Portugal")
    private val romeoAndJuliet = listOf(
        lisbon,
        mbRecording("01cf325d", "Paper and Silver", 497693, listOf(
            mbRelease("Mercury: Iron Harbor Live", "1984-03", "Official", "Album", "Live", rgId = "rg-mercury"),
            mbRelease("Mercury: Iron Harbor Live, Part One", "1984-03", "Official", "Album", "Live", rgId = "rg-mercury-1")),
            "live, 1983-07: Riverside Hall, London, UK"),
        mbRecording("4d75c61b", "Paper and Silver", 359400, listOf(mbRelease("Night Engines", "1980-10-17"))),
        mbRecording("ce4c9213", "Paper and Silver", 605973, listOf(mbRelease("On the Road", "1993-05-10", "Official", "Album", "Live")),
            "live, 1992-05: Arènes de Nîmes"),
    )

    private fun mbWeb(recordings: List<JSONObject>) = object : Http {
        override fun get(url: String, params: List<Pair<String, String>>, headers: Map<String, String>): HttpResponse? {
            val id = url.removePrefix("${MB_ROOT}recording/")
            val payload = if (id.isEmpty()) json("recordings" to jsonArray(*recordings.toTypedArray()))
            else recordings.firstOrNull { it.getString("id") == id } ?: return null
            return HttpResponse(200, payload.toString().toByteArray())
        }
    }

    @Test
    fun liveTrackKeepsItsAlbumWhenMatchedToABootleg() {
        val r = ReleaseLookup(mbWeb(romeoAndJuliet), sleep = {})
            .originalRelease("Iron Harbor", "Paper & Silver", "cb75334c", 500.0, album = "Mercury: Iron Harbor Live")!!
        assertEquals("Mercury: Iron Harbor Live" to 1984, r.album to r.year)
    }

    @Test
    fun liveTrackIsNeverMovedToTheStudioAlbumOrAnotherConcert() {
        val l = ReleaseLookup(mbWeb(romeoAndJuliet), sleep = {})
        assertNull(l.originalRelease("Iron Harbor", "Paper and Silver (Live)", duration = 360.0))
        assertNull(l.originalRelease("Iron Harbor", "Paper and Silver - Live at Wembley", duration = 360.0))
        assertNull(l.originalRelease("Iron Harbor", "Paper and Silver", duration = 360.0, album = "Live in Concert"))
        assertNull(l.originalRelease("Iron Harbor", "Paper and Silver", "ce4c9213", 360.0))
        assertNull(l.originalRelease("Iron Harbor", "Paper and Silver", duration = 460.0))
        assertEquals("Night Engines", l.originalRelease("Iron Harbor", "Paper and Silver", duration = 360.0)!!.album)
    }

    @Test
    fun albumTagThatIsAReleaseOfTheSongIsKept() {
        val l = ReleaseLookup(mbWeb(listOf(
            mbRecording("r-1", "Song", 200000, listOf(mbRelease("First Album", "1980"), mbRelease("Greatest Hits", "1990", "Official", "Album", "Compilation"))),
            mbRecording("r-2", "Song", 201000, listOf(mbRelease("Second Album", "1983"))),
            mbRecording("r-3", "Song", 200000, listOf(mbRelease("Basement Tapes", "1979", "Bootleg"))),
        )), sleep = {})
        fun original(album: String) = l.originalRelease("Band", "Song", duration = 200.0, album = album)?.album
        assertEquals("Second Album", original("Second Album"))
        assertEquals("Second Album", original("Second Album (2011 Remaster)"))
        assertEquals("First Album", original("Greatest Hits"))
        assertEquals("First Album", original("Not On MusicBrainz"))
        assertNull(original("Basement Tapes"))
    }

    @Test
    fun instrumentalPolicyMatchesThePiTagger() {
        val web = FakeWeb(linkedMapOf(LRCLIB_SEARCH to always(jsonArray(json("id" to 1, "artistName" to "Artist",
            "trackName" to "Song", "duration" to 215.0, "instrumental" to true)))))
        val t = AutoTagger(web)
        val opts = AutoTagOptions(release = false, cover = false, genre = false)
        assertEquals(INSTRUMENTAL_LYRICS, t.lookup(TrackTags(title = "Song", artist = "Artist", duration = 215.0), opts).values[Field.LYRICS])
        assertEquals(INSTRUMENTAL_LYRICS, t.lookup(TrackTags(title = "Song (Instrumental)", artist = "Artist", duration = 215.0), opts).values[Field.LYRICS])
        val before = web.calls.size
        assertTrue(t.lookup(TrackTags(title = "Song", artist = "Artist", lyrics = "[Instrumental]", duration = 215.0), opts).values.isEmpty())
        assertEquals(before, web.calls.size)
        val kept = t.lookup(TrackTags(title = "Song", artist = "Artist", lyrics = "Line one\nLine two of it", duration = 215.0), opts)
        assertNull(kept.values[Field.LYRICS])
        assertTrue(kept.log.any { "but kept the file's lyrics" in it })
    }

    @Test
    fun tagsNamingAnotherSongAreReplacedFromTheFilename() {
        val web = FakeWeb(linkedMapOf())
        val tags = TrackTags(title = "Velvet glitcH", artist = "Tera feat. NOVA", albumArtist = "VXLPRT",
            album = "Quiet Collateral", fileName = "VXLPRT - Quiet Collateral - 04 Classic Velvet Robbery.flac",
            duration = 227.0, lyrics = "[00:01.00]a\n[00:02.00]b\n[00:03.00]c")
        for (onlyMissing in listOf(true, false)) {
            val p = AutoTagger(web).lookup(tags, AutoTagOptions(release = false, cover = false, genre = false, onlyMissing = onlyMissing))
            assertEquals("VXLPRT" to "Classic Velvet Robbery", p.identityConflict)
            assertEquals("VXLPRT" to "Classic Velvet Robbery", p.values[Field.ARTIST] to p.values[Field.TITLE])
            assertNull(p.values[Field.LYRICS])
            assertTrue(p.dropLyrics)
            assertTrue(p.log.any { "using the filename: VXLPRT - Classic Velvet Robbery" in it })
        }
        assertTrue(web.calls.any { it.second.values.any { v -> "Classic Velvet Robbery" in v } })
        assertTrue(web.calls.none { it.second.values.any { v -> "Velvet glitcH" in v } })
    }
}
