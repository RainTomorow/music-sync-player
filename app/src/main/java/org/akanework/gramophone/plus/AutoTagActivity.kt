package org.akanework.gramophone.plus

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import com.musicsync.autotag.AutoTagOptions
import com.musicsync.autotag.AutoTagger
import com.musicsync.autotag.Cover
import com.musicsync.autotag.Field
import com.musicsync.autotag.INSTRUMENTAL_LYRICS
import com.musicsync.autotag.TrackTags
import com.musicsync.autotag.correctedIdentity
import com.musicsync.tagio.CoverChange
import com.musicsync.tagio.Picture
import com.musicsync.tagio.TagChange
import com.musicsync.tagio.TagField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.akanework.gramophone.logic.getFile
import org.akanework.gramophone.logic.gramophoneApplication
import org.akanework.gramophone.ui.BaseComposeActivity
import org.akanework.gramophone.ui.GramophoneTheme

/**
 * One-button auto-tag of the whole library: fills missing tags, covers and lyrics from the same
 * verified sources as the music-sync Pi tagger. Starts as soon as it opens.
 */
class AutoTagActivity : BaseComposeActivity() {
    companion object {
        fun start(context: Context) {
            context.startActivity(Intent(context, AutoTagActivity::class.java))
        }

        // Like the Pi tagger: release data, cover and lyrics; genres are left alone.
        private val OPTIONS = AutoTagOptions(release = true, genre = false, cover = true, lyrics = true, onlyMissing = true)
    }

    private class Entry(val name: String, val status: String, val ok: Boolean? = null)

    private val writeAccess = WriteAccess(this)
    private val rows = mutableStateListOf<Entry>()
    private var total by mutableIntStateOf(0)
    private var done by mutableIntStateOf(0)
    private var running by mutableStateOf(false)
    private var finished by mutableStateOf(false)
    private var summary by mutableStateOf("")
    private var phase by mutableStateOf("")
    private var job: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { GramophoneTheme { Screen() } }
        if (savedInstanceState == null) run()
    }

    private fun label(item: MediaItem) = listOfNotNull(item.mediaMetadata.artist, item.mediaMetadata.title).joinToString(" – ")

    /** Nothing a "fill missing" lookup could add, so the song needs no network at all. */
    private fun TrackTags.isComplete() =
        correctedIdentity(artist, albumArtist, fileName) == null &&
            !album.isNullOrBlank() && !date.isNullOrBlank() && !albumArtist.isNullOrBlank() &&
            !track.isNullOrBlank() && hasCover && (hasSyncedLyrics || isMarkedInstrumental)

    private fun run() {
        running = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        job = lifecycleScope.launch {
            var updated = 0
            var failed = 0
            try {
                // 1. Read the tags locally and keep only songs that miss something.
                val songs = gramophoneApplication.reader.songListFlow.first().filter { SongFiles.canEdit(it) }
                phase = "Checking tags"
                total = songs.size
                val todo = mutableListOf<Pair<MediaItem, TrackTags>>()
                for (song in songs) {
                    if (!isActive) break
                    try {
                        val tags = SongFiles.read(this@AutoTagActivity, song)
                            .toTrackTags(song.mediaMetadata.durationMs, song.getFile()?.name)
                        if (!tags.isComplete()) todo.add(song to tags)
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        rows.add(0, Entry(label(song), "can't read tags: ${e.message}", false))
                        failed++
                    }
                    done++
                }
                val complete = songs.size - todo.size - failed
                if (todo.isEmpty()) {
                    summary = "All ${songs.size} songs already complete" + if (failed > 0) ", $failed unreadable" else ""
                    return@launch
                }
                // 2. One consent dialog for exactly the songs that may change, then look them up.
                if (!writeAccess.request(todo.map { it.first })) {
                    summary = "Write access was not granted."
                    return@launch
                }
                phase = "Tagging"
                total = todo.size
                done = 0
                // One tagger for the run, so its MusicBrainz rate limit spans all requests.
                val tagger = AutoTagger()
                val albumCovers = AlbumCovers(this@AutoTagActivity, songs)
                for ((song, tags) in todo) {
                    if (!isActive) break
                    val name = label(song)
                    rows.add(0, Entry(name, "looking up…"))
                    try {
                        val result = withContext(Dispatchers.IO) {
                            // A cover is only added or, after an identity fix, replaced (it came with the other song).
                            val needsCover = !tags.hasCover || correctedIdentity(tags.artist, tags.albumArtist, tags.fileName) != null
                            val p = tagger.lookup(tags, OPTIONS, if (needsCover) albumCovers.forSong(song) else null)
                            val fields = p.values.mapKeys { it.key.toTagField() }.toMutableMap()
                            if (p.dropLyrics) fields[TagField.LYRICS] = ""
                            val cover = p.cover?.let { CoverChange.Replace(Picture(it.data, it.mime)) } ?: CoverChange.Keep
                            val change = TagChange(fields, cover)
                            if (!change.isEmpty) SongFiles.write(this@AutoTagActivity, song, change)
                            buildList {
                                p.identityConflict?.let { (a, t) -> add("artist and title from the filename ($a – $t)") }
                                if (p.values[Field.LYRICS] == INSTRUMENTAL_LYRICS) add("[Instrumental] mark")
                                else if (Field.LYRICS in p.values) add("${p.lyrics?.kind?.name?.lowercase()} lyrics")
                                else if (p.dropLyrics) add("removed the other song's lyrics")
                                if (p.cover != null) add(if (p.cover?.source == Cover.ALBUM_TRACKS) "the album's cover" else "cover")
                                val identity = if (p.identityConflict != null) setOf(Field.ARTIST, Field.TITLE) else emptySet()
                                addAll(p.values.keys.filter { it != Field.LYRICS && it !in identity }.map { it.name.lowercase().replace('_', ' ') })
                            }
                        }
                        rows[0] = if (result.isEmpty()) {
                            Entry(name, "nothing new found")
                        } else {
                            updated++
                            Entry(name, "updated: " + result.joinToString(", "), true)
                        }
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        rows[0] = Entry(name, "failed: ${e.message}", false)
                        failed++
                    }
                    done++
                }
                summary = "$updated updated, $complete already complete" + if (failed > 0) ", $failed failed" else ""
            } finally {
                running = false
                finished = true
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (updated > 0) gramophoneApplication.refreshLibraryAfterEdit()
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Screen() {
        Scaffold(topBar = {
            TopAppBar(
                title = { Text("Auto-tag library", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = { job?.cancel(); finish() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
            )
        }) { padding ->
            Column(Modifier
                .padding(padding)
                .fillMaxSize()
                .padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Fills in only what is missing (album, year, album artist, track, cover, synced lyrics), " +
                    "using verified matches like the Pi tagger. Songs that already have everything are skipped " +
                    "without going online. A cover the album's other tracks share comes first, and albums " +
                    "MusicBrainz doesn't list get their full date and track count from the artist's Bandcamp.",
                    style = MaterialTheme.typography.bodySmall)
                HorizontalDivider()
                LinearProgressIndicator(progress = { if (total == 0) 0f else done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
                Text(if (finished) summary else "$phase: $done / $total", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (running) OutlinedButton(onClick = { job?.cancel() }) { Text("Stop") }
                    else Button(onClick = ::finish) { Text("Done") }
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(rows) { r ->
                        Column {
                            Text(r.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(r.status, style = MaterialTheme.typography.bodySmall, color = when (r.ok) {
                                true -> MaterialTheme.colorScheme.primary
                                false -> MaterialTheme.colorScheme.error
                                null -> MaterialTheme.colorScheme.onSurfaceVariant
                            })
                        }
                    }
                }
            }
        }
    }
}
