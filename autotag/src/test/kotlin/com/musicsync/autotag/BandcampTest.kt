package com.musicsync.autotag

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** vxlprt - Quiet Collateral (2013) as Bandcamp lists it. */
private val QUIET_COLLATERAL = listOf(
    "Step In (Intro)" to 33.5937, "Put On Something Nice" to 236.382, "How To Hide A Ladder" to 198.4,
    "Classic Velvet Robbery" to 226.952, "Clever Way To Use The Sliding Doors" to 196.624,
    "Friendly Smoke" to 169.221, "Laundry Service" to 199.445, "Generic Bank Heist Song" to 182.544,
    "Gold Watch" to 243.488, "Getaway Gone Wrong" to 164.807, "City of Neon" to 181.682,
    "Quiet Collateral (Outro)" to 77.4794,
)
private const val ALBUM_URL = "https://vxlprt.bandcamp.com/album/quiet-collateral"
private const val FILE_NAME = "VXLPRT - Quiet Collateral - 04 Classic Velvet Robbery.flac"

private fun escape(s: String) = s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")

private val tralbum = json(
    "artist" to "vxlprt", "item_type" to "album", "url" to ALBUM_URL, "album_release_date" to "26 May 2013 00:00:00 GMT",
    "current" to json("title" to "Quiet Collateral", "release_date" to "26 May 2013 00:00:00 GMT"),
    "trackinfo" to jsonArray(*QUIET_COLLATERAL.mapIndexed { i, (t, d) -> json("track_num" to i + 1, "title" to t, "duration" to d) }
        .toTypedArray()),
)
private val albumPage = "<div data-tralbum=\"${escape(tralbum.toString())}\"></div>"

/** vxlprt's Bandcamp as MusicBrainz links it; Quiet Collateral isn't on MusicBrainz. */
private fun bandcampWeb(): FakeWeb {
    val items = jsonArray(json("page_url" to "/album/quiet-collateral", "title" to "Quiet Collateral", "type" to "album"))
    val music = "<ol data-client-items=\"${escape(items.toString())}\"></ol><li><a href=\"/album/everything?from=x\">" +
        "<div class=\"art\"></div><p class=\"title\">\n  Everything\n  </p></a></li>"
    return FakeWeb(linkedMapOf(
        "${MB_ROOT}artist/b05fbb7e" to always(json("relations" to jsonArray(
            json("type" to "soundcloud", "url" to json("resource" to "https://soundcloud.com/vxlprt")),
            json("type" to "bandcamp", "url" to json("resource" to "https://vxlprt.bandcamp.com/")),
        ))),
        "${MB_ROOT}artist/" to always(json("artists" to jsonArray(json("id" to "b05fbb7e", "name" to "vxlprt", "score" to 100)))),
        "https://vxlprt.bandcamp.com/music" to always(music),
        ALBUM_URL to always(albumPage),
    ))
}

class BandcampTest {
    private val wrongTags = TrackTags(title = "Velvet glitcH", artist = "Tera feat. NOVA", albumArtist = "VXLPRT",
        album = "Quiet Collateral", date = "2013", track = "4", hasCover = true, duration = 226.95, fileName = FILE_NAME)

    @Test
    fun albumMissingFromMusicBrainzGetsItsDateAndTrackCountFromBandcamp() {
        val web = bandcampWeb()
        val p = AutoTagger(web).lookup(wrongTags, AutoTagOptions(genre = false, cover = false, lyrics = false, onlyMissing = true))
        assertNull(p.release)
        assertEquals(mapOf(Field.ARTIST to "VXLPRT", Field.TITLE to "Classic Velvet Robbery", Field.DATE to "2013-05-26",
            Field.TRACK to "4/12"), p.values)
        assertEquals(setOf(Field.DATE, Field.TRACK), p.upgrades)
        assertEquals(ALBUM_URL, p.bandcamp?.url)
        assertTrue(p.log.any { it.startsWith("[bandcamp] Quiet Collateral (2013-05-26), track 4 of 12") }, p.log.toString())
        assertTrue(web.calls.none { "bandcamp.com/search" in it.first })
    }

    @Test
    fun bandcampOnlyAddsPrecision() {
        val tags = TrackTags(title = "Classic Velvet Robbery", artist = "VXLPRT", album = "Quiet Collateral",
            date = "2012", track = "5", duration = 226.95)
        val p = AutoTagger(bandcampWeb()).lookup(tags, AutoTagOptions(genre = false, cover = false, lyrics = false))
        assertNotNull(p.bandcamp)
        assertTrue(p.values.isEmpty(), p.values.toString())
        val filled = AutoTagger(bandcampWeb()).lookup(tags.copy(date = null, track = "4/10"),
            AutoTagOptions(genre = false, cover = false, lyrics = false))
        assertEquals(mapOf(Field.DATE to "2013-05-26"), filled.values)
        val zero = AutoTagger(bandcampWeb()).lookup(tags.copy(track = "4/0"), AutoTagOptions(genre = false, cover = false, lyrics = false))
        assertEquals("4/12", zero.values[Field.TRACK])
    }

    @Test
    fun bandcampAlbumMustListTheTrackAtTheSameLength() {
        val web = bandcampWeb()
        val lookup = ReleaseLookup(web, sleep = {})
        val found = lookup.bandcamp("VXLPRT", "Classic Velvet Robbery", "Quiet Collateral", 226.95)
        assertNotNull(found)
        assertEquals(listOf<Any?>("Quiet Collateral", "2013-05-26", 4, 12, ALBUM_URL),
            listOf(found.album, found.date, found.trackNumber, found.trackTotal, found.url))
        assertNull(lookup.bandcamp("VXLPRT", "Classic Velvet Robbery", "Quiet Collateral", 240.0)) // another version
        assertNull(lookup.bandcamp("VXLPRT", "Velvet glitcH", "Quiet Collateral", 226.95)) // not on the album
        assertNull(lookup.bandcamp("VXLPRT", "Classic Velvet Robbery", "Early Work (2011-2014)", 226.95)) // album not on the site
        assertNull(lookup.bandcamp("VXLPRT", "Classic Velvet Robbery", null, 226.95)) // no album tag
        assertNull(lookup.bandcamp("Someone Else", "Classic Velvet Robbery", "Quiet Collateral", 226.95))
        assertEquals(1, web.count("https://vxlprt.bandcamp.com/music"))
    }

    @Test
    fun readsBandcampPages() {
        assertEquals("2013-05-26", bandcampDate("26 May 2013 00:00:00 GMT"))
        assertEquals("1999-12-01", bandcampDate("1 Dec 1999 00:00:00 GMT"))
        assertNull(bandcampDate("sometime"))
        val album = bandcampAlbum(albumPage)!!
        assertEquals(listOf<Any?>("Quiet Collateral", "vxlprt", "2013-05-26", 12), listOf(album.album, album.artist, album.date, album.tracks.size))
        assertEquals(Triple("Classic Velvet Robbery", 226.952, 4), album.tracks[3])
        // A one-release site shows the album itself on /music.
        assertEquals(mapOf("Quiet Collateral" to ALBUM_URL), bandcampAlbums("https://vxlprt.bandcamp.com", albumPage))
        assertNull(bandcampAlbums("https://vxlprt.bandcamp.com", "<title>Client Challenge</title>"))
        assertNull(bandcampAlbum("<title>Client Challenge</title>"))
    }

    @Test
    fun albumArtistCreditingTheTaggedArtistIsNoConflict() {
        assertNull(correctedIdentity("Calvin Brooks and The Pilots", "Remy Holloway with Calvin Brooks & The Pilots",
            "Remy Holloway - Wear Yourself Out.flac"))
        assertEquals("VXLPRT" to "Classic Velvet Robbery", correctedIdentity("Tera feat. NOVA", "VXLPRT", FILE_NAME))
    }

    @Test
    fun theAlbumsSharedCoverComesFirst() {
        val web = FakeWeb(linkedMapOf())
        val shared = Cover.of(png(600, 600), Cover.ALBUM_TRACKS, "Quiet Collateral")!!
        val batch = AutoTagOptions(release = false, genre = false, lyrics = false, onlyMissing = true)
        // An identity fix replaces the cover too: the old one came with the other song.
        assertSame(shared, AutoTagger(web).lookup(wrongTags, batch, shared).cover)
        val right = wrongTags.copy(title = "Classic Velvet Robbery", artist = "VXLPRT")
        assertNull(AutoTagger(web).lookup(right, batch, shared).cover)
        assertSame(shared, AutoTagger(web).lookup(right.copy(hasCover = false), batch, shared).cover)
        assertSame(shared, AutoTagger(web).lookup(right, AutoTagOptions(release = false, genre = false, lyrics = false), shared).cover)
        assertTrue(web.calls.none { it.first.startsWith(ITUNES_SEARCH) || it.first.startsWith(DEEZER_SEARCH) })
    }
}
