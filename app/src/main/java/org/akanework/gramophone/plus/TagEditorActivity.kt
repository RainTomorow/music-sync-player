package org.akanework.gramophone.plus

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import com.musicsync.autotag.AutoTagOptions
import com.musicsync.autotag.AutoTagger
import com.musicsync.autotag.Candidate
import com.musicsync.autotag.Cover
import com.musicsync.autotag.Field
import com.musicsync.autotag.LyricsKind
import com.musicsync.autotag.Proposal
import com.musicsync.autotag.INSTRUMENTAL_LYRICS
import com.musicsync.autotag.fmtTime
import com.musicsync.autotag.isInstrumentalMarker
import com.musicsync.autotag.isSynced
import com.musicsync.autotag.lastStampMs
import com.musicsync.autotag.lrcLines
import com.musicsync.autotag.sameAlbum
import com.musicsync.autotag.shiftLrc
import com.musicsync.autotag.syncedToPlain
import com.musicsync.tagio.AudioInfo
import com.musicsync.tagio.CoverChange
import com.musicsync.tagio.InvalidTagValue
import com.musicsync.tagio.Picture
import com.musicsync.tagio.TagChange
import com.musicsync.tagio.TagField
import com.musicsync.tagio.TagSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.akanework.gramophone.logic.getFile
import org.akanework.gramophone.logic.gramophoneApplication
import org.akanework.gramophone.logic.toMediaStoreId
import org.akanework.gramophone.ui.BaseComposeActivity
import org.akanework.gramophone.ui.GramophoneTheme
import java.util.Locale

private val FIELD_LABELS = linkedMapOf(
    TagField.TITLE to "Title", TagField.ARTIST to "Artist", TagField.ALBUM to "Album",
    TagField.ALBUM_ARTIST to "Album artist", TagField.DATE to "Year", TagField.TRACK to "Track",
    TagField.DISC to "Disc", TagField.GENRE to "Genre", TagField.LYRICS to "Lyrics",
)

fun AudioInfo.describe(): String = buildList {
    add(format.substringBefore(' ').uppercase(Locale.ROOT))
    if (bitsPerSample > 0) add("$bitsPerSample-bit")
    if (sampleRate > 0) add(String.format(Locale.ROOT, "%.1f kHz", sampleRate / 1000.0).replace(".0 ", " "))
    if (bitrateKbps > 0) add("$bitrateKbps kbps")
    if (durationSec > 0) add(fmtTime(durationSec))
}.joinToString(" · ")

class TagEditorActivity : BaseComposeActivity() {
    companion object {
        private const val EXTRA_ID = "mediaStoreId"

        fun open(context: Context, item: MediaItem) {
            if (!SongFiles.canEdit(item)) {
                Toast.makeText(context, "Tags of this file can't be edited", Toast.LENGTH_SHORT).show()
                return
            }
            context.startActivity(Intent(context, TagEditorActivity::class.java)
                .putExtra(EXTRA_ID, item.mediaId.toMediaStoreId()))
        }

        /** For the player, whose controller items lack the file path; the editor resolves the id itself. */
        fun open(context: Context, mediaId: String) {
            val id = mediaId.toMediaStoreId() ?: return
            context.startActivity(Intent(context, TagEditorActivity::class.java).putExtra(EXTRA_ID, id))
        }
    }

    private val writeAccess = WriteAccess(this)
    private var item: MediaItem? = null
    private var original: TagSnapshot? = null
    private val values = mutableStateMapOf<TagField, String>()
    private var cover by mutableStateOf<ByteArray?>(null)
    private var coverChange by mutableStateOf<CoverChange>(CoverChange.Keep)
    private var info by mutableStateOf<AudioInfo?>(null)
    private var title by mutableStateOf("")
    private var busy by mutableStateOf<String?>(null)
    private var message by mutableStateOf<String?>(null)
    private var proposal by mutableStateOf<Proposal?>(null)
    private var pendingCover by mutableStateOf<Cover?>(null)
    private var candidates by mutableStateOf<List<Candidate>?>(null)
    private var confirmDiscard by mutableStateOf(false)

    private val dirty get() = original?.let { o -> values.any { (f, v) -> v != o[f] } } == true || coverChange != CoverChange.Keep

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getLongExtra(EXTRA_ID, -1)
        lifecycleScope.launch {
            val found = gramophoneApplication.reader.idMapFlow.first()[id]
            if (found == null || !SongFiles.canEdit(found)) {
                finish()
                return@launch
            }
            item = found
            title = found.getFile()?.name ?: ""
            busy = "Reading tags…"
            try {
                val snap = SongFiles.read(this@TagEditorActivity, found)
                original = snap
                for (f in FIELD_LABELS.keys) values[f] = snap[f]
                cover = snap.cover?.data
                info = snap.info
            } catch (e: Exception) {
                message = "Can't read tags: ${e.message}"
            }
            busy = null
        }
        setContent { GramophoneTheme { Editor() } }
    }

    private fun currentTags() = TagSnapshot(values.toMap(), cover?.let { Picture(it, "image/*") }, info)
        .toTrackTags(item?.mediaMetadata?.durationMs, item?.getFile()?.name)

    /** The cover the album's other tracks share. */
    private suspend fun sharedAlbumCover(): Cover? = withContext(Dispatchers.IO) {
        val song = item ?: return@withContext null
        runCatching { AlbumCovers(this@TagEditorActivity, gramophoneApplication.reader.songListFlow.first()).shared(song) }.getOrNull()
    }

    private fun autoFill() {
        lifecycleScope.launch {
            busy = "Looking up MusicBrainz, cover art and lyrics…"
            val shared = sharedAlbumCover()
            // The album's own cover is already there: no other cover is proposed.
            val hasIt = shared != null && cover?.contentEquals(shared.data) == true
            val p = withContext(Dispatchers.IO) {
                runCatching { AutoTagger().lookup(currentTags(), AutoTagOptions(cover = !hasIt), shared.takeUnless { hasIt }) }
            }
            busy = null
            p.onSuccess { if (it.isEmpty && it.lyrics == null) message = "Nothing verified found.\n\n" + it.log.joinToString("\n") else proposal = it }
                .onFailure { message = "Lookup failed: ${it.message}" }
        }
    }

    private fun findLyrics() {
        lifecycleScope.launch {
            busy = "Searching LRCLIB, NetEase and Genius…"
            val c = withContext(Dispatchers.IO) { runCatching { AutoTagger().lyricsCandidates(currentTags()) } }
            busy = null
            c.onSuccess { candidates = it }.onFailure { message = "Lyrics search failed: ${it.message}" }
        }
    }

    private fun fetchCover() {
        lifecycleScope.launch {
            busy = "Looking for the original cover…"
            val shared = sharedAlbumCover()
            if (shared != null && cover?.contentEquals(shared.data) == true) {
                busy = null
                message = "This is already the album's cover: its other tracks share it."
                return@launch
            }
            val p = withContext(Dispatchers.IO) {
                runCatching { AutoTagger().lookup(currentTags(), AutoTagOptions(genre = false, lyrics = false), shared) }
            }
            busy = null
            val found = p.getOrNull()?.cover
            val album = values[TagField.ALBUM].orEmpty()
            when {
                found == null -> message = "No verified cover found."
                // A store may only have the song on another release (a compilation): ask first.
                album.isNotBlank() && found.album?.let { !sameAlbum(it, album) } == true -> pendingCover = found
                else -> useCover(found)
            }
        }
    }

    private fun useCover(found: Cover) {
        cover = found.data
        coverChange = CoverChange.Replace(Picture(found.data, found.mime))
    }

    private fun save() {
        val song = item ?: return
        val o = original ?: return
        val change = TagChange(values.filter { (f, v) -> v != o[f] }, coverChange)
        if (change.isEmpty) {
            finish()
            return
        }
        lifecycleScope.launch {
            busy = "Saving…"
            try {
                if (!writeAccess.request(listOf(song))) {
                    message = "Write access was not granted."
                    return@launch
                }
                SongFiles.write(this@TagEditorActivity, song, change)
                gramophoneApplication.refreshLibraryAfterEdit()
                Toast.makeText(this@TagEditorActivity, "Tags saved", Toast.LENGTH_SHORT).show()
                finish()
            } catch (e: InvalidTagValue) {
                message = e.message
            } catch (e: Exception) {
                message = "Saving failed, the file was left unchanged: ${e.message}"
            } finally {
                busy = null
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Editor() {
        BackHandler(enabled = dirty) { confirmDiscard = true }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            lifecycleScope.launch {
                val pic = withContext(Dispatchers.IO) { runCatching { Covers.fromUri(this@TagEditorActivity, uri) } }
                pic.onSuccess {
                    cover = it.data
                    coverChange = CoverChange.Replace(it)
                }.onFailure { message = "Not a usable image: ${it.message}" }
            }
        }
        Scaffold(
            topBar = {
                Column {
                    TopAppBar(
                        title = { Text("Edit tags", maxLines = 1) },
                        navigationIcon = {
                            IconButton(onClick = { if (dirty) confirmDiscard = true else finish() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                            }
                        },
                        actions = {
                            IconButton(onClick = ::autoFill, enabled = busy == null && original != null) {
                                Icon(Icons.Filled.AutoAwesome, "Auto-fill online")
                            }
                            IconButton(onClick = ::save, enabled = busy == null && original != null) {
                                Icon(Icons.Filled.Check, "Save")
                            }
                        },
                    )
                    if (busy != null) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            },
        ) { padding ->
            Column(
                Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                busy?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CoverImage(cover, 112)
                    Spacer(Modifier.width(14.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        info?.let { Text(it.describe(), style = MaterialTheme.typography.bodySmall) }
                        // Cover actions only; the auto-fill button in the toolbar looks up the tags.
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            AssistChip(onClick = { picker.launch("image/*") }, label = { Text("Change", maxLines = 1) },
                                leadingIcon = { Icon(Icons.Filled.Image, null, Modifier.size(18.dp)) })
                            AssistChip(onClick = ::fetchCover, enabled = busy == null, label = { Text("Find cover", maxLines = 1) },
                                leadingIcon = { Icon(Icons.Filled.CloudDownload, null, Modifier.size(18.dp)) })
                            if (cover != null) {
                                AssistChip(onClick = { cover = null; coverChange = CoverChange.Remove }, label = { Text("Remove", maxLines = 1) },
                                    leadingIcon = { Icon(Icons.Filled.Delete, null, Modifier.size(18.dp)) })
                            }
                        }
                    }
                }
                TagTextField(TagField.TITLE)
                TagTextField(TagField.ARTIST)
                TagTextField(TagField.ALBUM)
                TagTextField(TagField.ALBUM_ARTIST)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TagTextField(TagField.DATE, Modifier.weight(1f))
                    TagTextField(TagField.TRACK, Modifier.weight(1f))
                    TagTextField(TagField.DISC, Modifier.weight(1f))
                }
                TagTextField(TagField.GENRE)
                LyricsSection()
                Spacer(Modifier.height(24.dp))
            }
        }
        proposal?.let { ProposalDialog(it) }
        candidates?.let { CandidatesDialog(it) }
        message?.let {
            AlertDialog(onDismissRequest = { message = null }, confirmButton = { TextButton({ message = null }) { Text("OK") } },
                text = { Text(it, modifier = Modifier.verticalScroll(rememberScrollState())) })
        }
        pendingCover?.let { c ->
            AlertDialog(
                onDismissRequest = { pendingCover = null },
                title = { Text("Cover of another release") },
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CoverImage(c.data, 72)
                        Spacer(Modifier.width(12.dp))
                        Text("${c.source} only has this song on “${c.album}”, not on “${values[TagField.ALBUM]}”. " +
                            "Use its cover anyway?", style = MaterialTheme.typography.bodyMedium)
                    }
                },
                confirmButton = { TextButton({ useCover(c); pendingCover = null }) { Text("Use it") } },
                dismissButton = { TextButton({ pendingCover = null }) { Text("Cancel") } },
            )
        }
        if (confirmDiscard) {
            AlertDialog(
                onDismissRequest = { confirmDiscard = false },
                title = { Text("Discard changes?") },
                confirmButton = { TextButton({ finish() }) { Text("Discard") } },
                dismissButton = { TextButton({ confirmDiscard = false }) { Text("Keep editing") } },
            )
        }
    }

    @Composable
    private fun TagTextField(field: TagField, modifier: Modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = values[field] ?: "",
            onValueChange = { values[field] = it },
            label = { Text(FIELD_LABELS.getValue(field)) },
            singleLine = true,
            enabled = original != null,
            modifier = modifier,
        )
    }

    @Composable
    private fun LyricsSection() {
        val text = values[TagField.LYRICS] ?: ""
        val synced = isSynced(text)
        val durationMs = info?.durationSec?.let { (it * 1000).toLong() } ?: item?.mediaMetadata?.durationMs
        val status = when {
            text.isBlank() -> "No lyrics"
            isInstrumentalMarker(text) -> "Marked instrumental"
            synced -> "Synced · ${lrcLines(text).size} timed lines"
            else -> "Plain lyrics"
        }
        val late = if (synced && durationMs != null) lastStampMs(text)?.takeIf { it > durationMs + 1500 } else null
        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.MusicNote, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(status, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = ::findLyrics, enabled = busy == null && original != null) { Text("Find online") }
        }
        if (late != null) {
            Text("Timestamps run past the end of the track (${fmtTime(late / 1000.0)} > ${fmtTime(durationMs!! / 1000.0)}): " +
                "these lyrics are for a longer version.", color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
        }
        if (text.isBlank()) {
            AssistChip(onClick = { values[TagField.LYRICS] = INSTRUMENTAL_LYRICS }, label = { Text("♪ Mark instrumental") })
        }
        if (synced) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AssistChip(onClick = { values[TagField.LYRICS] = shiftLrc(text, -500) }, label = { Text("−0.5 s") })
                AssistChip(onClick = { values[TagField.LYRICS] = shiftLrc(text, 500) }, label = { Text("+0.5 s") })
                AssistChip(onClick = { values[TagField.LYRICS] = syncedToPlain(text) }, label = { Text("Strip timestamps") })
            }
        }
        OutlinedTextField(
            value = text,
            onValueChange = { values[TagField.LYRICS] = it },
            label = { Text("Lyrics (plain or LRC)") },
            minLines = 6,
            maxLines = 18,
            enabled = original != null,
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = if (synced) FontFamily.Monospace else FontFamily.Default),
            modifier = Modifier.fillMaxWidth(),
        )
    }

    @Composable
    private fun ProposalDialog(p: Proposal) {
        val current = currentTags()
        val changes = p.changes(current)
        val checked = remember(p) {
            mutableStateMapOf<Field, Boolean>().apply {
                val identity = if (p.identityConflict != null) setOf(Field.ARTIST, Field.TITLE) else emptySet()
                for ((f, _) in changes) {
                    put(f, current[f].isNullOrBlank() || f in identity || f in p.upgrades || (f == Field.LYRICS && !current.hasSyncedLyrics))
                }
            }
        }
        // The album's own cover also replaces one that came with another song's tags.
        var takeCover by remember(p) {
            mutableStateOf(p.cover != null && (cover == null || (p.cover?.source == Cover.ALBUM_TRACKS && p.identityConflict != null)))
        }
        var dropLyrics by remember(p) { mutableStateOf(p.dropLyrics) }
        var showLog by remember(p) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { proposal = null },
            title = { Text("Found online") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    p.identityConflict?.let {
                        Text("The tags look like another song: the filename and album artist say ${it.first} – ${it.second}.",
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    p.release?.let { Text("MusicBrainz: ${it.album} (${it.year ?: "?"})", style = MaterialTheme.typography.bodySmall) }
                    p.bandcamp?.let {
                        Text("Bandcamp: ${it.album} (${it.date ?: "?"}), track ${it.trackNumber ?: "?"} of ${it.trackTotal}",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (p.cover != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { takeCover = !takeCover }) {
                            Checkbox(takeCover, { takeCover = it })
                            CoverImage(p.cover!!.data, 56)
                            Spacer(Modifier.width(8.dp))
                            Text(coverLabel(p.cover!!), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    for ((f, v) in changes) {
                        Row(verticalAlignment = Alignment.Top, modifier = Modifier.clickable { checked[f] = !(checked[f] ?: false) }) {
                            Checkbox(checked[f] ?: false, { checked[f] = it })
                            Column(Modifier.padding(top = 12.dp)) {
                                Text(FIELD_LABELS.getValue(f.toTagField()), style = MaterialTheme.typography.labelMedium)
                                val shown = if (f == Field.LYRICS && v == INSTRUMENTAL_LYRICS) {
                                    "$INSTRUMENTAL_LYRICS (no vocals: ${p.log.lastOrNull { it.startsWith("[lyrics]") } ?: "title says so"})"
                                } else if (f == Field.LYRICS) {
                                    val l = p.lyrics
                                    "${l?.kind?.name?.lowercase() ?: ""} lyrics from ${l?.source ?: "?"} (${l?.artist} – ${l?.title}), " +
                                        "${v.lines().size} lines"
                                } else v
                                val old = current[f]
                                if (!old.isNullOrBlank() && f != Field.LYRICS) Text("was: $old", style = MaterialTheme.typography.bodySmall)
                                Text(shown, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    if (p.dropLyrics) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { dropLyrics = !dropLyrics }) {
                            Checkbox(dropLyrics, { dropLyrics = it })
                            Text("Remove the current lyrics (they belong to the other song)", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if (changes.isEmpty() && p.cover == null && !p.dropLyrics) Text("Your tags already match.")
                    TextButton({ showLog = !showLog }) { Text(if (showLog) "Hide details" else "Details") }
                    if (showLog) {
                        Text(p.log.joinToString("\n"), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                    }
                }
            },
            confirmButton = {
                TextButton({
                    for ((f, v) in changes) if (checked[f] == true) values[f.toTagField()] = v
                    if (dropLyrics) values[TagField.LYRICS] = ""
                    if (takeCover) p.cover?.let {
                        cover = it.data
                        coverChange = CoverChange.Replace(Picture(it.data, it.mime))
                    }
                    proposal = null
                }) { Text("Apply") }
            },
            dismissButton = { TextButton({ proposal = null }) { Text("Cancel") } },
        )
    }

    @Composable
    private fun CandidatesDialog(list: List<Candidate>) {
        var preview by remember(list) { mutableStateOf<Candidate?>(null) }
        val shown = preview
        AlertDialog(
            onDismissRequest = { candidates = null },
            title = { Text(if (shown == null) "Lyrics candidates" else "${shown.artist} – ${shown.title}") },
            text = {
                if (shown != null) {
                    Text(shown.text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.verticalScroll(rememberScrollState()))
                } else if (list.isEmpty()) {
                    Text("No results from LRCLIB, NetEase or Genius.")
                } else Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (c in list.filter { it.kind != null || it.reasons.isNotEmpty() }.take(30)) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (c.ok) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh)
                                .clickable(enabled = c.text.isNotBlank()) { preview = c }
                                .padding(10.dp),
                        ) {
                            Text("${c.artist} – ${c.title}", style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val kind = when (c.kind) {
                                LyricsKind.SYNCED -> "synced"
                                LyricsKind.PLAIN -> "plain"
                                LyricsKind.INSTRUMENTAL -> "instrumental"
                                null -> "no text"
                            }
                            val delta = c.delta?.let { " · Δ${Math.round(it)}s" } ?: ""
                            Text("${c.source} · $kind$delta · score ${String.format(Locale.ROOT, "%.2f", c.score)}",
                                style = MaterialTheme.typography.bodySmall)
                            if (!c.ok && c.reasons.isNotEmpty()) {
                                Text(c.reasons.joinToString("; "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (shown != null) TextButton({
                    values[TagField.LYRICS] = shown.text
                    candidates = null
                }) { Text("Use these lyrics") }
            },
            dismissButton = {
                TextButton({ if (shown != null) preview = null else candidates = null }) { Text(if (shown != null) "Back" else "Close") }
            },
        )
    }
}

private fun decodeThumbnail(data: ByteArray, maxPx: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
    return BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample })
}

private fun coverLabel(c: Cover) = if (c.source == Cover.ALBUM_TRACKS) "The cover the album's other tracks share" else
    "Cover ${c.width}×${c.height} from ${c.source}" + (c.album?.let { " (“$it”)" } ?: "")

@Composable
fun CoverImage(data: ByteArray?, sizeDp: Int) {
    val bitmap = remember(data) { data?.let { runCatching { decodeThumbnail(it, 512) }.getOrNull() } }
    Box(
        Modifier
            .size(sizeDp.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(bitmap.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(Icons.Filled.MusicNote, null)
        }
    }
}
