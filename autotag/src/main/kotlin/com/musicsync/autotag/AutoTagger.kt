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
    /** The artist's Bandcamp album, for albums MusicBrainz doesn't list. */
    val bandcamp: BandcampRelease? = null,
    /** Fields whose new value only adds precision (2013 -> 2013-05-26, 4 -> 4/12). */
    val upgrades: Set<Field> = emptySet(),
) {
    /** Fields whose proposed value differs from the current one. */
    fun changes(current: TrackTags): Map<Field, String> =
        values.filter { (f, v) -> v.isNotBlank() && v.trim() != current[f]?.trim() }

    val isEmpty get() = values.isEmpty() && cover == null
}

/** Empty or a placeholder the Pi tagger also ignores ("Unknown", "Track 01"). */
internal fun isPlaceholder(value: String?) = value.isNullOrBlank() || value.trim().lowercase() in PLACEHOLDERS

private val PLACEHOLDERS = setOf("unknown", "unknown artist", "track", "track 1", "track 01")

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
 * filename and album artist) is looked up by the filename. Albums MusicBrainz doesn't list get
 * their full date and track count from the artist's Bandcamp, and a cover the album's other
 * tracks share (found by the app) comes before any store's.
 */
class AutoTagger(http: Http = UrlConnectionHttp(), private val sink: (String) -> Unit = {}) {
    private val lines = ArrayList<String>()
    private val log: (String) -> Unit = { synchronized(lines) { lines.add(it) }; sink(it) }
    private val releases = ReleaseLookup(http, log)
    private val lyricsFinder = LyricsFinder(http, log)

    fun lookup(original: TrackTags, options: AutoTagOptions = AutoTagOptions(), albumCover: Cover? = null): Proposal {
        synchronized(lines) { lines.clear() }
        val fixed = correctedIdentity(original.artist, original.albumArtist, original.fileName)
        if (fixed != null) {
            log("[identity] tags name another song (${original.artist} - ${original.title}); " +
                "using the filename: ${fixed.first} - ${fixed.second}")
        }
        // Tags without an artist or title: the filename names the song, as beets reads it on the Pi.
        val named = if (fixed == null && (isPlaceholder(original.artist) || isPlaceholder(original.title))) identifyFromFilename(original) else null
        val tags = when {
            // The old lyrics belong to that other song, so they don't count.
            fixed != null -> original.copy(artist = fixed.first, title = fixed.second, lyrics = null)
            named != null -> original.copy(artist = original.artist.takeUnless(::isPlaceholder) ?: named.first,
                title = original.title.takeUnless(::isPlaceholder) ?: named.second)
            else -> original
        }
        val q = makeQuery(listOf(tags.artist, tags.albumArtist), listOf(tags.title), tags.album, tags.duration)
        if (q.pairs.isEmpty()) {
            log("[autotag] skipped: need an artist and a title (the tags have none, and MusicBrainz didn't confirm the filename)")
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
        // The identity fix replaces filled tags even in "fill missing" mode, like the Pi tagger.
        if (fixed != null) {
            values[Field.ARTIST] = fixed.first
            values[Field.TITLE] = fixed.second
        }
        if (named != null) {
            if (isPlaceholder(original.artist)) values[Field.ARTIST] = tags.artist!!
            if (isPlaceholder(original.title)) values[Field.TITLE] = tags.title!!
        }

        var release: Release? = null
        if (options.release || options.cover) {
            // Searched with straight quotes, as the Pi does after sanitizing the tags ("It’s" breaks the phrase).
            release = releases.originalRelease(sanitizeQuotes(artist), sanitizeQuotes(title), tags.mbTrackId, tags.duration, altTitles, tags.album)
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
        // Bandcamp only adds precision, so it applies in "fill missing" mode too, like on the Pi.
        val upgrades = LinkedHashSet<Field>()
        val bandcamp = if (options.release && release == null) releases.bandcamp(artist, title, tags.album, tags.duration, altTitles) else null
        if (bandcamp != null) {
            val date = original.date?.trim().orEmpty()
            if (bandcamp.date != null && (date.isEmpty() || date == bandcamp.date.take(4))) {
                values[Field.DATE] = bandcamp.date
                upgrades += Field.DATE
            }
            val number = original.track.orEmpty().substringBefore('/').trim().trimStart('0')
            val total = original.track.orEmpty().substringAfter('/', "").trim().trimStart('0') // beets writes 0
            if (bandcamp.trackNumber != null && number in setOf("", bandcamp.trackNumber.toString()) && total.isEmpty()) {
                values[Field.TRACK] = "${bandcamp.trackNumber}/${bandcamp.trackTotal}"
                upgrades += Field.TRACK
            }
            log("[bandcamp] ${bandcamp.album} (${bandcamp.date ?: "?"}), track ${bandcamp.trackNumber ?: "?"} of " +
                "${bandcamp.trackTotal} (${bandcamp.url})")
        }

        // The album's shared cover also replaces one that came with the other song.
        val cover = when {
            !options.cover -> null
            albumCover != null && (fixed != null || !(options.onlyMissing && tags.hasCover)) -> {
                log("[cover] the album's other tracks share a cover: used it")
                albumCover
            }
            options.onlyMissing && tags.hasCover -> null
            else -> releases.cover(artist, title, release, altTitles)
        }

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
        for (f in listOf(Field.TITLE, Field.ARTIST, Field.ALBUM, Field.ALBUM_ARTIST, Field.GENRE)) values.computeIfPresent(f) { _, v -> sanitizeQuotes(v) }
        return Proposal(values, cover, found, release, lines.toList(), fixed, dropLyrics, bandcamp, upgrades)
    }

    private fun identifyFromFilename(original: TrackTags): Pair<String, String>? {
        val fn = filenameIdentity(original.fileName) ?: return null
        val artist = original.artist.takeUnless(::isPlaceholder) ?: fn.first ?: return null
        val title = original.title.takeUnless(::isPlaceholder) ?: fn.second
        val found = releases.identifyFromFilename(artist, title, original.duration)
        found?.let { (a, t) -> log("[filename] MusicBrainz confirms \"$artist - $title\" as $a - $t") }
        return found
    }

    /** Every lyrics candidate with its verdict, for the manual lyrics finder. */
    fun lyricsCandidates(tags: TrackTags): List<Candidate> =
        lyricsFinder.searchAll(listOf(tags.artist, tags.albumArtist), listOf(tags.title), tags.album, tags.duration)
}
