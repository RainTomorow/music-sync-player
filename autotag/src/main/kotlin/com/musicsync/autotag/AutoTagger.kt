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
    val fileName: String? = null,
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
    val isMarkedInstrumental get() = isInstrumentalMarker(lyrics)
    val hasPlainLyrics get() = !lyrics.isNullOrBlank() && !hasSyncedLyrics && !isMarkedInstrumental
}

class Proposal(
    val values: Map<Field, String>,
    val cover: Cover?,
    val lyrics: Candidate?,
    val release: Release?,
    val log: List<String>,
    /** The filename's (artist, title) when the tags name another song. */
    val identityConflict: Pair<String, String>? = null,
    /** The file's lyrics belong to that other song and nothing replaces them. */
    val dropLyrics: Boolean = false,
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
 * returned [Proposal]. Like the music-sync tagger: existing synced lyrics are never replaced,
 * plain lyrics are only upgraded to synced ones, "[Instrumental]" is written only when the
 * title says so or every source agrees, and a track whose tags name another song (per its
 * filename and album artist) is looked up by the filename.
 */
class AutoTagger(http: Http = UrlConnectionHttp(), private val sink: (String) -> Unit = {}) {
    private val lines = ArrayList<String>()
    private val log: (String) -> Unit = { synchronized(lines) { lines.add(it) }; sink(it) }
    private val releases = ReleaseLookup(http, log)
    private val lyricsFinder = LyricsFinder(http, log)

    fun lookup(original: TrackTags, options: AutoTagOptions = AutoTagOptions()): Proposal {
        synchronized(lines) { lines.clear() }
        val fixed = correctedIdentity(original.artist, original.albumArtist, original.fileName)
        if (fixed != null) {
            log("[identity] tags name another song (${original.artist} - ${original.title}); " +
                "the filename says: ${fixed.first} - ${fixed.second}")
            if (options.onlyMissing) {
                log("[identity] skipped: fix the artist and title in the editor first")
                return Proposal(emptyMap(), null, null, null, lines.toList(), fixed)
            }
        }
        // The old lyrics belong to that other song, so they don't count.
        val tags = if (fixed != null) original.copy(artist = fixed.first, title = fixed.second, lyrics = null) else original
        val q = makeQuery(listOf(tags.artist, tags.albumArtist), listOf(tags.title), tags.album, tags.duration)
        if (q.pairs.isEmpty()) {
            log("[autotag] skipped: need an artist and a title")
            return Proposal(emptyMap(), null, null, null, lines.toList(), fixed)
        }
        val (artist, title) = q.pairs[0]
        val altTitles = listOfNotNull(tags.title).filter { it != title }
        val values = LinkedHashMap<Field, String>()
        fun propose(field: Field, value: String?) {
            if (value.isNullOrBlank()) return
            if (options.onlyMissing && !original[field].isNullOrBlank()) return
            values[field] = value
        }
        if (fixed != null) {
            propose(Field.ARTIST, fixed.first)
            propose(Field.TITLE, fixed.second)
        }

        var release: Release? = null
        if (options.release || options.cover) {
            release = releases.originalRelease(artist, title, tags.mbTrackId, tags.duration, altTitles, tags.album)
            log(release?.let { (if (it.album == tags.album) "[mb] kept release: " else "[mb] original release: ") +
                "${it.album} (${it.year ?: "?"})" } ?: "[mb] no verified release")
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
        if (options.lyrics) {
            when {
                tags.isMarkedInstrumental -> log("[lyrics] skipped: marked instrumental")
                tags.lyrics.isNullOrBlank() && (isInstrumentalTitle(tags.title) || isInstrumentalTitle(title)) -> {
                    values[Field.LYRICS] = INSTRUMENTAL_LYRICS
                    log("[lyrics] the title says instrumental: tagged $INSTRUMENTAL_LYRICS")
                }
                !tags.hasSyncedLyrics -> {
                    found = lyricsFinder.find(listOf(tags.artist, artist), listOf(tags.title, title),
                        release?.album ?: tags.album, tags.duration, syncedOnly = tags.hasPlainLyrics)
                    when {
                        found == null -> {}
                        found.kind == LyricsKind.INSTRUMENTAL && tags.hasPlainLyrics ->
                            log("[lyrics] instrumental per ${found.source}, but kept the file's lyrics")
                        found.kind == LyricsKind.INSTRUMENTAL -> {
                            values[Field.LYRICS] = INSTRUMENTAL_LYRICS
                            log("[lyrics] instrumental per ${found.source} (${found.artist} - ${found.title}): tagged $INSTRUMENTAL_LYRICS")
                        }
                        else -> values[Field.LYRICS] = found.text
                    }
                }
            }
        }
        val dropLyrics = fixed != null && !original.lyrics.isNullOrBlank() && Field.LYRICS !in values
        if (dropLyrics) log("[identity] the file's lyrics belong to that other song: remove them")
        return Proposal(values, cover, found, release, lines.toList(), fixed, dropLyrics)
    }

    /** Every lyrics candidate with its verdict, for the manual lyrics finder. */
    fun lyricsCandidates(tags: TrackTags): List<Candidate> =
        lyricsFinder.searchAll(listOf(tags.artist, tags.albumArtist), listOf(tags.title), tags.album, tags.duration)
}
