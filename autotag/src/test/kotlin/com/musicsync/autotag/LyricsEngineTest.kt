package com.musicsync.autotag

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val SYNCED = "[00:12.30]First line\n[00:15.00]Second line\n[00:19.80]Third line\n[03:30.00]Last line"
private const val PLAIN = "First line\nSecond line\nThird line\nLast line"

private fun lrcItem(
    id: Int, artist: String, title: String, duration: Double, synced: String? = SYNCED, plain: String? = PLAIN,
    album: String = "", instrumental: Boolean = false,
) = json("id" to id, "trackName" to title, "artistName" to artist, "albumName" to album, "duration" to duration,
    "instrumental" to instrumental, "syncedLyrics" to synced, "plainLyrics" to plain)

internal const val GENIUS_PAGE = """<html><body><div class="Header">Nav</div>
<div data-lyrics-container="true" class="Lyrics__Container-sc-1"><div class="LyricsHeader__Container-sc-2">12 Contributors<span>Song Lyrics</span></div>[Verse 1]<br/>Line <a href="#"><span>one</span></a> &amp; more<br/>Line two<div data-exclude-from-selection="true"><span>You might also like</span></div></div>
<div class="RightSidebar">ad</div>
<div data-lyrics-container="true" class="Lyrics__Container-sc-1">[Chorus]<br>Line three<br/><i>Line four</i></div>
<div class="Footer">footer</div></body></html>"""

class LyricsEngineTest {
    private fun finder(vararg routes: Pair<String, (Map<String, String>) -> Any?>): Pair<LyricsFinder, FakeWeb> {
        val web = FakeWeb(linkedMapOf(*routes))
        return LyricsFinder(web) to web
    }

    @Test
    fun matchingBasics() {
        assertEquals("ночнаясмена", compact("Ночная смена"))
        assertEquals("beyonce", compact("Beyoncé"))
        assertEquals(1.0, artistSimilarity("Зима", "Zima"))
        assertEquals(1.0, artistSimilarity("Zima", "Зима (Zima)"))
        assertTrue(titleSimilarity("Love", "Love Story") < TITLE_MIN)
        assertTrue(artistSimilarity("The Beatles", "The Rolling Stones") < ARTIST_MIN)
        assertTrue(artistSimilarity("The Kooks", "The Hooks") < ARTIST_MIN)
        assertEquals(1.0, titleSimilarity("Hey Jude", "Hey Jude - Remastered 2015"))
        assertEquals(setOf("live"), versionMarkers("Song (Live at Wembley)"))
        assertEquals("Johnny Cash", naturalOrderName("Cash, Johnny"))
        assertNull(naturalOrderName("Tyler, The Creator"))
        assertEquals("Muse" to "Uprising", makeQuery(listOf("Unknown Artist", null), listOf("Muse - Uprising"), "", 305.0).pairs[0])
    }

    @Test
    fun geniusContainers() {
        assertEquals("[Verse 1]\nLine one & more\nLine two\n[Chorus]\nLine three\nLine four", parseGeniusHtml(GENIUS_PAGE))
    }

    @Test
    fun geniusPreloadedStateFallback() {
        val state = json("songPage" to json("lyricsData" to json("body" to json("html" to "<p>Ligne un<br>L'autre été</p>"))))
        val literal = state.toString().replace("\\", "\\\\").replace("'", "\\'")
        val page = "<script>window.__PRELOADED_STATE__ = JSON.parse('$literal');</script>"
        assertEquals("Ligne un\nL'autre été", parseGeniusHtml(page))
    }

    @Test
    fun exactLrclibGetCostsOneRequest() {
        val (f, web) = finder(LRCLIB_GET to always(lrcItem(1, "Queen", "Bohemian Rhapsody", 215.0, album = "A Night at the Opera")))
        val c = f.find(listOf("Queen"), listOf("Bohemian Rhapsody"), "A Night at the Opera", 214.6)!!
        assertEquals("lrclib" to LyricsKind.SYNCED, c.source to c.kind)
        assertEquals(1, web.calls.size)
    }

    @Test
    fun cyrillicTrackIsFound() {
        val synced = "[00:12.30]Тихий вечер\n[00:15.00]Над рекой огни\n[00:19.80]Ждут шагов твоих"
        val (f, _) = finder(LRCLIB_SEARCH to always(jsonArray(lrcItem(7, "Зима", "Ночная смена", 285.0, synced, null))))
        val c = f.find(listOf("Зима"), listOf("Ночная смена"), "", 284.0)!!
        assertEquals("lrclib" to LyricsKind.SYNCED, c.source to c.kind)
    }

    @Test
    fun wrongArtistAndPrefixTitlesAreRejected() {
        val (f, web) = finder(LRCLIB_SEARCH to always(jsonArray(lrcItem(1, "The Rolling Stones", "Angie", 215.0),
            lrcItem(2, "The Beatles", "Angie Baby", 215.0))))
        assertNull(f.find(listOf("The Beatles"), listOf("Angie"), "", 215.0))
        assertEquals(1, web.count(GENIUS_SEARCH))
    }

    @Test
    fun longerVersionIsDemotedAndSyncedFoundElsewhere() {
        val (f, _) = finder(
            LRCLIB_SEARCH to always(jsonArray(lrcItem(1, "Artist", "Song", 245.0))),
            NETEASE_SEARCH to always(json("result" to json("songs" to jsonArray(
                json("id" to 11, "name" to "Song", "artists" to jsonArray(json("name" to "Artist")), "album" to json("name" to "LP"), "duration" to 216000),
                json("id" to 12, "name" to "Song", "artists" to jsonArray(json("name" to "Another")), "album" to json("name" to "LP"), "duration" to 215000),
            )))),
            NETEASE_LYRIC to { p -> if (p["id"] == "11") json("lrc" to json("lyric" to SYNCED)) else null },
        )
        val c = f.find(listOf("Artist"), listOf("Song"), "", 215.0)!!
        assertEquals(Triple("netease", LyricsKind.SYNCED, 11), Triple(c.source, c.kind, c.ref))
    }

    @Test
    fun plainFallbackWhenNoSourceHasSynced() {
        val (f, web) = finder(LRCLIB_SEARCH to always(jsonArray(lrcItem(1, "Artist", "Song", 245.0))))
        val c = f.find(listOf("Artist"), listOf("Song"), "", 215.0)!!
        assertEquals("lrclib" to LyricsKind.PLAIN, c.source to c.kind)
        assertEquals(PLAIN, c.text)
        assertEquals(0, web.count(GENIUS_SEARCH))
    }

    @Test
    fun extendedMixGivesPlainLyricsForRadioEdit() {
        val (f, _) = finder(LRCLIB_SEARCH to always(jsonArray(lrcItem(1, "Artist", "Song", 450.0))))
        val c = f.find(listOf("Artist"), listOf("Song"), "", 210.0)!!
        assertEquals(LyricsKind.PLAIN to PLAIN, c.kind to c.text)
    }

    @Test
    fun repriseIsNotTheSong() {
        val (f, _) = finder(LRCLIB_SEARCH to always(jsonArray(lrcItem(1, "Artist", "Song (Reprise)", 70.0, synced = null))))
        assertNull(f.find(listOf("Artist"), listOf("Song"), "", 210.0))
    }

    @Test
    fun syncedRunningPastTheEndIsWrittenAsPlain() {
        val (f, _) = finder(LRCLIB_SEARCH to always(jsonArray(lrcItem(1, "Artist", "Song", 200.0, plain = null))))
        val c = f.find(listOf("Artist"), listOf("Song"), "", 200.0)!!
        assertEquals(LyricsKind.PLAIN to PLAIN, c.kind to c.text)
    }

    @Test
    fun syncedOnlyNeverReturnsPlainNorAsksGenius() {
        val (f, web) = finder(LRCLIB_SEARCH to always(jsonArray(lrcItem(1, "Artist", "Song", 215.0, synced = null))))
        assertNull(f.find(listOf("Artist"), listOf("Song"), "", 215.0, syncedOnly = true))
        assertEquals(0, web.count(GENIUS_SEARCH))
    }

    @Test
    fun instrumentalNeedsEverySourceToAgree() {
        val (f, web) = finder(LRCLIB_SEARCH to always(jsonArray(lrcItem(1, "Artist", "Song", 215.0, null, null, instrumental = true))))
        assertEquals(LyricsKind.INSTRUMENTAL, f.find(listOf("Artist"), listOf("Song"), "", 216.0, syncedOnly = true)!!.kind)
        assertTrue(web.count(NETEASE_SEARCH) > 0 && web.count(GENIUS_SEARCH) > 0)
    }

    @Test
    fun instrumentalFlagAndLyricsElsewhereGiveNeither() {
        val flagged = always(jsonArray(lrcItem(1, "Artist", "Song", 215.0, null, null, instrumental = true)))
        val log = ArrayList<String>()
        val web = FakeWeb(linkedMapOf(
            LRCLIB_SEARCH to flagged,
            NETEASE_SEARCH to always(json("result" to json("songs" to jsonArray(json("id" to 11, "name" to "Song",
                "artists" to jsonArray(json("name" to "Artist")), "album" to json("name" to "LP"), "duration" to 215000))))),
            NETEASE_LYRIC to always(json("lrc" to json("lyric" to SYNCED))),
        ))
        assertNull(LyricsFinder(web) { log.add(it) }.find(listOf("Artist"), listOf("Song"), "", 215.0))
        assertTrue("[lyrics] lrclib marks it instrumental but netease has lyrics: using neither" in log)
        val search = json("response" to json("sections" to jsonArray(json("type" to "song", "hits" to jsonArray(
            json("type" to "song", "result" to json("id" to 2, "title" to "Song", "primary_artist" to json("name" to "Artist"),
                "url" to "https://genius.com/Artist-song-lyrics", "lyrics_state" to "complete")))))))
        val (f2, _) = finder(LRCLIB_SEARCH to flagged, GENIUS_SEARCH to always(search),
            "https://genius.com/Artist-song-lyrics" to always(GENIUS_PAGE))
        assertNull(f2.find(listOf("Artist"), listOf("Song"), "", 215.0, syncedOnly = true))
    }

    @Test
    fun instrumentalFlagNeedsTheExactTrack() {
        val (f, _) = finder(LRCLIB_SEARCH to always(jsonArray(lrcItem(1, "Artist", "Songs", 215.0, null, null, instrumental = true))))
        assertNull(f.find(listOf("Artist"), listOf("Song"), "", 215.0))
        val (g, _) = finder(LRCLIB_SEARCH to always(jsonArray(lrcItem(1, "Artist", "Song", 215.0, null, null, instrumental = true,
            album = "Song (Instrumental Version)"))))
        assertNull(g.find(listOf("Artist"), listOf("Song"), "", 215.0))
        assertEquals(LyricsKind.INSTRUMENTAL, g.find(listOf("Artist"), listOf("Song"), "Song (Instrumental Version)", 215.0)!!.kind)
    }

    @Test
    fun instrumentalTitles() {
        for (t in listOf("Song (Instrumental)", "Song [Inst.]", "Song - Instrumental Version", "Song (Instrumental ver.)",
            "Song (feat. X) [Instrumental]", "Song (Original Instrumental Mix)", "Песня (инструментал)", "曲 (インスト)")) {
            assertTrue(isInstrumentalTitle(t), t)
        }
        for (t in listOf("Song (Karaoke Version)", "Song (Off Vocal)", "Song (Live at the Smithsonian Inst.)",
            "Instrumental", "Instrumental Love", "Song", null)) {
            assertTrue(!isInstrumentalTitle(t), t)
        }
        assertTrue(isInstrumentalMarker("[Instrumental]") && isInstrumentalMarker(" инструментал ") && !isInstrumentalMarker("Instrumental break\nla"))
    }

    @Test
    fun instrumentalFlagOfAnotherRecordingIsIgnored() {
        val (f, _) = finder(LRCLIB_SEARCH to always(jsonArray(lrcItem(1, "Artist", "Song", 300.0, null, null, instrumental = true))))
        assertNull(f.find(listOf("Artist"), listOf("Song"), "", 216.0))
    }

    @Test
    fun karaokeVersionIsRejected() {
        val (f, _) = finder(LRCLIB_SEARCH to always(jsonArray(lrcItem(1, "Artist", "Song (Karaoke Version)", 215.0))))
        assertNull(f.find(listOf("Artist"), listOf("Song"), "", 215.0))
    }

    @Test
    fun genericTitlesNeedTheAlbum() {
        val (f, _) = finder(LRCLIB_SEARCH to always(jsonArray(lrcItem(1, "Artist", "Intro", 60.0, album = "Other Album"))))
        assertNull(f.find(listOf("Artist"), listOf("Intro"), "My Album", 60.0))
    }

    @Test
    fun geniusSkipsTranslationPages() {
        val search = json("response" to json("sections" to jsonArray(json("type" to "song", "hits" to jsonArray(
            json("type" to "song", "result" to json("id" to 1, "title" to "Ночная смена (English Translation)",
                "primary_artist" to json("name" to "Genius English Translations"),
                "url" to "https://genius.com/translation", "lyrics_state" to "complete")),
            json("type" to "song", "result" to json("id" to 2, "title" to "Ночная смена (Nochnaya smena)",
                "primary_artist" to json("name" to "Зима (Zima)"), "artist_names" to "Зима (Zima)",
                "url" to "https://genius.com/Zima-nochnaya-smena-lyrics", "lyrics_state" to "complete")),
        )))))
        val page = GENIUS_PAGE.replace("Line one", "Тихий вечер").replace("Line two", "Над рекой огни")
            .replace("Line three", "Ждут шагов твоих").replace("Line four", "Звёздная пыль")
        val (f, _) = finder(
            GENIUS_SEARCH to always(search),
            "https://genius.com/Zima-nochnaya-smena-lyrics" to always(page),
            "https://genius.com/translation" to always("<div data-lyrics-container=\"true\">Warm place<br>x</div>"),
        )
        val c = f.find(listOf("Зима"), listOf("Ночная смена"), "", 285.0)!!
        assertEquals(Triple("genius", LyricsKind.PLAIN, "https://genius.com/Zima-nochnaya-smena-lyrics"), Triple(c.source, c.kind, c.url))
        assertTrue("Над рекой огни" in c.text)
    }

    @Test
    fun lyricsInWrongScriptAreRejected() {
        val (f, _) = finder(LRCLIB_SEARCH to always(jsonArray(lrcItem(1, "Зима", "Ночная смена", 285.0, synced = null,
            plain = "Warm place, but the streets are waiting\nfor our footprints"))))
        assertNull(f.find(listOf("Зима"), listOf("Ночная смена"), "", 285.0))
    }

    @Test
    fun networkDown() {
        val (f, _) = finder()
        assertNull(f.find(listOf("Artist"), listOf("Song"), "Album", 215.0))
    }

    @Test
    fun malformedResponsesAreIgnored() {
        val (f, _) = finder(
            LRCLIB_SEARCH to always("{\"error\": \"oops\"}"),
            LRCLIB_GET to always("not json"),
            NETEASE_SEARCH to always("[1, 2, 3]"),
            GENIUS_SEARCH to always(json("response" to "weird")),
        )
        assertNull(f.find(listOf("Artist"), listOf("Song"), "Album", 215.0))
    }

    @Test
    fun searchAllReportsRejections() {
        val (f, _) = finder(LRCLIB_SEARCH to always(jsonArray(lrcItem(1, "Artist", "Song", 215.0), lrcItem(2, "Other", "Song", 215.0))))
        val cands = f.searchAll(listOf("Artist"), listOf("Song"), "", 215.0)
        assertTrue(cands[0].ok)
        val bad = cands.first { it.artist == "Other" }
        assertTrue(!bad.ok && bad.reasons.any { "artist" in it })
        assertNotNull(cands[0].synced)
    }
}
