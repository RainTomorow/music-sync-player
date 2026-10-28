package com.musicsync.autotag

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val UNTAGGED = "0AB41 Owen Marsh and the Tides - It`s too early.flac"

/** MusicBrainz's word search for the filename: several releases of the song, one of them a longer live take. */
private fun delia(lengthMs: Int) = json(
    "id" to "rec-$lengthMs", "score" to 100, "title" to "It’s Too Early", "length" to lengthMs,
    "artist-credit" to jsonArray(json("name" to "Owen Marsh and the Tides", "joinphrase" to "")),
    "releases" to jsonArray(json("id" to "rel-delia", "status" to "Official", "release-group" to json(
        "id" to "rg-delia", "title" to "Delia and Other Assorted Love Songs", "first-release-date" to "1970-11",
        "primary-type" to "Album", "secondary-types" to jsonArray()))),
)

class FilenameTest {
    private fun web() = FakeWeb(linkedMapOf("${MB_ROOT}recording/" to always(json("recordings" to jsonArray(delia(323880), delia(225000))))))

    @Test
    fun untaggedFileIsIdentifiedFromItsFilename() {
        val web = web()
        val p = AutoTagger(web).lookup(TrackTags(duration = 220.8, fileName = UNTAGGED),
            AutoTagOptions(genre = false, cover = false, lyrics = false, onlyMissing = true))
        // Straight quotes, as the Pi writes them.
        assertEquals("Owen Marsh and the Tides" to "It's Too Early", p.values[Field.ARTIST] to p.values[Field.TITLE])
        assertEquals("Delia and Other Assorted Love Songs", p.values[Field.ALBUM])
        assertTrue(p.log.any { "[filename] MusicBrainz confirms \"0AB41 Owen Marsh and the Tides - It`s too early\"" in it }, p.log.toString())
        assertTrue(web.calls.any { it.second["query"] == "recording:(It s too early) AND artist:(0AB41 Owen Marsh and the Tides)" })
        // Placeholder tags count as none; real tags are never replaced.
        val placeholder = AutoTagger(web()).lookup(TrackTags(title = "Track 01", artist = "Unknown", duration = 220.8, fileName = UNTAGGED),
            AutoTagOptions(release = false, genre = false, cover = false, lyrics = false))
        assertEquals("Owen Marsh and the Tides", placeholder.values[Field.ARTIST])
        val tagged = AutoTagger(web()).lookup(TrackTags(title = "Silk Collar Blues", artist = "Owen Marsh", duration = 220.8, fileName = UNTAGGED),
            AutoTagOptions(release = false, genre = false, cover = false, lyrics = false))
        assertNull(tagged.values[Field.ARTIST])
    }

    @Test
    fun quotesAndDashesAreStraightenedLikeOnThePi() {
        assertEquals("It's \"Late\" - Live 'n' Loud", sanitizeQuotes("It’s “Late” – Live `n´ Loud"))
    }

    @Test
    fun filenameMustNameTheArtistAndTheLengthMustAgree() {
        val lookup = ReleaseLookup(web(), sleep = {})
        assertNotNull(lookup.identifyFromFilename("0AB41 Owen Marsh and the Tides", "It`s too early", 220.8))
        assertNull(lookup.identifyFromFilename("0AB41 Owen Marsh and the Tides", "It`s too early", 400.0))
        assertNull(lookup.identifyFromFilename("0AB41 Owen Marsh and the Tides", "It`s too early", null))
        assertNull(lookup.identifyFromFilename("Someone Else", "It`s too early", 220.8))
        assertNull(lookup.identifyFromFilename("0AB41 Owen Marsh and the Tides", "Silk Collar Blues", 220.8))
        val skipped = AutoTagger(web()).lookup(TrackTags(duration = 400.0, fileName = UNTAGGED),
            AutoTagOptions(genre = false, cover = false, lyrics = false))
        assertTrue(skipped.values.isEmpty())
        assertTrue(skipped.log.any { it.startsWith("[autotag] skipped") }, skipped.log.toString())
    }

    @Test
    fun releaseGroupFrontThatIsNotSquareIsTheLastResort() {
        val web = FakeWeb(linkedMapOf(
            "${CAA_ROOT}rg-24/front-1200" to always(png(1200, 1011)),
            ITUNES_SEARCH to always(json("results" to jsonArray())),
            DEEZER_SEARCH to always(json("data" to jsonArray())),
        ))
        val release = Release("12 Evenings", 1991, "rg-24", null, "Owen Marsh", 4, null, 1, false)
        val cover = ReleaseLookup(web, sleep = {}).cover("Owen Marsh", "Silk Collar Blues", release)
        assertEquals(listOf<Any?>("coverartarchive", 1200, 1011, "12 Evenings"), listOf(cover?.source, cover?.width, cover?.height, cover?.album))
        // A cover far from square (a booklet spread) still isn't used.
        val wide = FakeWeb(linkedMapOf("${CAA_ROOT}rg-24/front-1200" to always(png(1200, 600))))
        assertNull(ReleaseLookup(wide, sleep = {}).cover("Owen Marsh", "Silk Collar Blues", release))
    }
}
