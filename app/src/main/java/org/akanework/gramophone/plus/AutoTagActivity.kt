package org.akanework.gramophone.plus

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.preference.PreferenceManager
import com.musicsync.autotag.AutoTagOptions
import com.musicsync.autotag.AutoTagger
import com.musicsync.autotag.Field
import com.musicsync.autotag.INSTRUMENTAL_LYRICS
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
import org.akanework.gramophone.logic.toMediaStoreId
import org.akanework.gramophone.ui.BaseComposeActivity
import org.akanework.gramophone.ui.GramophoneTheme

/** Fills missing tags, covers and lyrics of many songs from the same verified online sources. */
class AutoTagActivity : BaseComposeActivity() {
    companion object {
        private const val EXTRA_IDS = "mediaStoreIds"
        private const val EXTRA_TITLE = "title"

        fun start(context: Context, title: String?, items: List<MediaItem>) {
            val ids = items.filter { SongFiles.canEdit(it) }.mapNotNull { it.mediaId.toMediaStoreId() }
            if (ids.isEmpty()) {
                Toast.makeText(context, "None of these files can be tagged", Toast.LENGTH_SHORT).show()
                return
            }
            context.startActivity(Intent(context, AutoTagActivity::class.java)
                .putExtra(EXTRA_IDS, ids.toLongArray()).putExtra(EXTRA_TITLE, title))
        }
    }

    private class Entry(val name: String, val status: String, val ok: Boolean? = null)

    private val writeAccess = WriteAccess(this)
    private var songs by mutableStateOf(emptyList<MediaItem>())
    private val rows = mutableStateListOf<Entry>()
    private var done by mutableIntStateOf(0)
    private var running by mutableStateOf(false)
    private var finished by mutableStateOf(false)
    private var summary by mutableStateOf("")
    private var job: Job? = null
    private val prefs by lazy { PreferenceManager.getDefaultSharedPreferences(this) }
    private var optLyrics by mutableStateOf(true)
    private var optCover by mutableStateOf(true)
    private var optRelease by mutableStateOf(true)
    private var optGenre by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        optLyrics = prefs.getBoolean("autotag_lyrics", true)
        optCover = prefs.getBoolean("autotag_cover", true)
        optRelease = prefs.getBoolean("autotag_release", true)
        optGenre = prefs.getBoolean("autotag_genre", false)
        val ids = intent.getLongArrayExtra(EXTRA_IDS) ?: longArrayOf()
        lifecycleScope.launch {
            val map = gramophoneApplication.reader.idMapFlow.first()
            songs = ids.asList().mapNotNull { map[it] }
        }
        setContent { GramophoneTheme { Screen(intent.getStringExtra(EXTRA_TITLE) ?: "Selected songs") } }
    }

    private fun label(item: MediaItem) = listOfNotNull(item.mediaMetadata.artist, item.mediaMetadata.title).joinToString(" – ")

    private fun run() {
        prefs.edit {
            putBoolean("autotag_lyrics", optLyrics)
            putBoolean("autotag_cover", optCover)
            putBoolean("autotag_release", optRelease)
            putBoolean("autotag_genre", optGenre)
        }
        val options = AutoTagOptions(release = optRelease, genre = optGenre, cover = optCover, lyrics = optLyrics, onlyMissing = true)
        running = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        job = lifecycleScope.launch {
            var updated = 0
            var failed = 0
            try {
                if (!writeAccess.request(songs)) {
                    summary = "Write access was not granted."
                    return@launch
                }
                // One tagger for the batch, so its MusicBrainz rate limit spans all requests.
                val tagger = AutoTagger()
                for (song in songs) {
                    if (!isActive) break
                    val name = label(song)
                    rows.add(0, Entry(name, "looking up…"))
                    try {
                        val result = withContext(Dispatchers.IO) {
                            val snap = SongFiles.read(this@AutoTagActivity, song)
                            val p = tagger.lookup(snap.toTrackTags(song.mediaMetadata.durationMs, song.getFile()?.name), options)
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
                                if (p.cover != null) add("cover")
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
                summary = "$updated of ${songs.size} songs updated" + if (failed > 0) ", $failed failed" else ""
            } finally {
                running = false
                finished = true
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    @Composable
    private fun Option(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !running && !finished) { onChange(!value) }) {
            Checkbox(value, onChange, enabled = !running && !finished)
            Text(label, style = MaterialTheme.typography.bodyLarge)
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Screen(title: String) {
        Scaffold(topBar = {
            TopAppBar(
                title = { Text("Auto-tag: $title", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = { job?.cancel(); finish() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
            )
        }) { padding ->
            Column(Modifier
                .padding(padding)
                .fillMaxSize()
                .padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Fills in only what is missing, using verified matches (title, artist and track length must agree). " +
                    "Existing synced lyrics are never replaced; plain lyrics are upgraded to synced ones. " +
                    "[Instrumental] is written only when the title says so or every lyrics source agrees. " +
                    "When the artist tag contradicts both the filename and the album artist, the artist and title " +
                    "are taken from the filename and the other song's lyrics are removed, as on the Pi.",
                    style = MaterialTheme.typography.bodySmall)
                Option("Lyrics (LRCLIB, NetEase, Genius)", optLyrics) { optLyrics = it }
                Option("Cover art (Cover Art Archive, iTunes, Deezer)", optCover) { optCover = it }
                Option("Album, year, album artist, track/disc (MusicBrainz)", optRelease) { optRelease = it }
                Option("Genre (MusicBrainz)", optGenre) { optGenre = it }
                HorizontalDivider()
                val total = songs.size
                if (running || finished) {
                    LinearProgressIndicator(progress = { if (total == 0) 0f else done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
                    Text(if (finished) summary else "$done / $total", style = MaterialTheme.typography.titleSmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        finished -> Button(onClick = ::finish) { Text("Done") }
                        running -> OutlinedButton(onClick = { job?.cancel() }) { Text("Stop") }
                        else -> Button(onClick = ::run, enabled = total > 0 && (optLyrics || optCover || optRelease || optGenre)) {
                            Text("Start ($total songs)")
                        }
                    }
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
