package com.musicsync.autotag

enum class Field { TITLE, ARTIST, ALBUM, ALBUM_ARTIST, DATE, TRACK, DISC, GENRE, LYRICS }

/** Current tags of a file, as read by the app. */
data class TrackTags(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val date: String? = null,
    val track: String? = null,
    val disc: String? = null,
    val genre: String? = null,
    val lyrics: String? = null,
    val hasCover: Boolean = false,
    val duration: Double? = null,
    val mbTrackId: String? = null,
) {
    operator fun get(field: Field): String? = when (field) {
        Field.TITLE -> title
        Field.ARTIST -> artist
        Field.ALBUM -> album
        Field.ALBUM_ARTIST -> albumArtist
        Field.DATE -> date
        Field.TRACK -> track
        Field.DISC -> disc
        Field.GENRE -> genre
        Field.LYRICS -> lyrics
    }

    val hasSyncedLyrics get() = isSynced(lyrics)
    val hasPlainLyrics get() = !lyrics.isNullOrBlank() && !hasSyncedLyrics
}

class Proposal(
    val values: Map<Field, String>,
    val cover: Cover?,
    val lyrics: Candidate?,
    val release: Release?,
    val log: List<String>,
) {
    /** Fields whose proposed value differs from the current one. */
    fun changes(current: TrackTags): Map<Field, String> =
        values.filter { (f, v) -> v.isNotBlank() && v.trim() != current[f]?.trim() }

    val isEmpty get() = values.isEmpty() && cover == null
}

class AutoTagOptions(
    val release: Boolean = true,
    val genre: Boolean = true,
    val cover: Boolean = true,
    val lyrics: Boolean = true,
    /** Only propose values for empty fields (batch "fill missing"). */
    val onlyMissing: Boolean = false,
)

/**
 * Online enrichment of one track: original release (album, year, album artist, track/disc),
 * genre, cover and verified lyrics. Nothing is written here; the app shows or applies the
 * returned [Proposal]. Existing synced lyrics are never replaced and existing plain lyrics are
 * only upgraded to synced ones, like the music-sync tagger.
 */
class AutoTagger(http: Http = UrlConnectionHttp(), private val sink: (String) -> Unit = {}) {
    private val lines = ArrayList<String>()
    private val log: (String) -> Unit = { synchronized(lines) { lines.add(it) }; sink(it) }
    private val releases = ReleaseLookup(http, log)
    private val lyricsFinder = LyricsFinder(http, log)

    fun lookup(tags: TrackTags, options: AutoTagOptions = AutoTagOptions()): Proposal {
        synchronized(lines) { lines.clear() }
        val q = makeQuery(listOf(tags.artist, tags.albumArtist), listOf(tags.title), tags.album, tags.duration)
        if (q.pairs.isEmpty()) {
            log("[autotag] skipped: need an artist and a title")
            return Proposal(emptyMap(), null, null, null, lines.toList())
        }
        val (artist, title) = q.pairs[0]
        val altTitles = listOfNotNull(tags.title).filter { it != title }
        val values = LinkedHashMap<Field, String>()
        fun propose(field: Field, value: String?) {
            if (value.isNullOrBlank()) return
            if (options.onlyMissing && !tags[field].isNullOrBlank()) return
            values[field] = value
        }

        var release: Release? = null
        if (options.release || options.cover) {
            release = releases.originalRelease(artist, title, tags.mbTrackId, tags.duration, altTitles)
            log(release?.let { "[mb] ${it.album} (${it.year ?: "?"})" } ?: "[mb] no verified release")
        }
        if (options.release && release != null) {
            propose(Field.ALBUM, release.album)
            propose(Field.DATE, release.year?.toString())
            propose(Field.ALBUM_ARTIST, release.albumArtist)
            propose(Field.TRACK, release.trackNumber?.let { n -> release.trackTotal?.let { "$n/$it" } ?: "$n" })
            propose(Field.DISC, release.discNumber?.toString())
        }
        if (options.genre && release?.releaseGroupId != null && !(options.onlyMissing && !tags.genre.isNullOrBlank())) {
            propose(Field.GENRE, releases.genres(release.releaseGroupId).joinToString("; ").ifEmpty { null })
        }

        val cover = if (options.cover && !(options.onlyMissing && tags.hasCover)) {
            releases.cover(artist, title, release, altTitles)
        } else null

        var found: Candidate? = null
        if (options.lyrics && !tags.hasSyncedLyrics) {
            found = lyricsFinder.find(listOf(tags.artist, artist), listOf(tags.title, title),
                release?.album ?: tags.album, tags.duration, syncedOnly = tags.hasPlainLyrics)
            when {
                found == null -> {}
                found.kind == LyricsKind.INSTRUMENTAL -> log("[lyrics] instrumental, nothing to write")
                else -> values[Field.LYRICS] = found.text
            }
        }
        return Proposal(values, cover, found, release, lines.toList())
    }

    /** Every lyrics candidate with its verdict, for the manual lyrics finder. */
    fun lyricsCandidates(tags: TrackTags): List<Candidate> =
        lyricsFinder.searchAll(listOf(tags.artist, tags.albumArtist), listOf(tags.title), tags.album, tags.duration)
}
