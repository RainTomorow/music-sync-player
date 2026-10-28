package org.akanework.gramophone.plus

import android.net.Uri
import androidx.media3.common.MediaItem
import java.text.Normalizer
import java.util.Locale

/**
 * Finds the library file a playlist line means when its path doesn't name one exactly. Playlists
 * written elsewhere (music-sync, a PC, another player) often differ in root (`/storage/<sd>/` vs
 * `/storage/emulated/0/`, a missing or extra `Music/`, `D:\Music\`), separators or letter case;
 * Android shared storage and FAT/exFAT SD cards are case-insensitive anyway. A path matches the
 * file sharing the longest run of trailing segments with it (file name at least), compared
 * case-insensitively, and only when that best match is unique.
 */
class SuffixMatcher<T>(paths: Map<String, T>) {
    private val byName = HashMap<String, MutableList<Pair<List<String>, T>>>()

    init {
        for ((path, item) in paths) {
            val segs = segments(path)
            segs.lastOrNull()?.let { byName.getOrPut(it) { ArrayList(1) }.add(segs to item) }
        }
    }

    fun find(path: String): T? {
        val want = segments(path)
        val candidates = byName[want.lastOrNull() ?: return null] ?: return null
        var best: T? = null
        var bestScore = 0
        var unique = false
        for ((segs, item) in candidates) {
            val score = commonSuffix(want, segs)
            if (score > bestScore) {
                best = item
                bestScore = score
                unique = true
            } else if (score == bestScore) {
                unique = false
            }
        }
        return if (unique) best else null
    }

    companion object {
        fun segments(path: String): List<String> =
            Normalizer.normalize(path.replace('\\', '/'), Normalizer.Form.NFC).lowercase(Locale.ROOT)
                .split('/').filter { it.isNotEmpty() && it != "." }

        private fun commonSuffix(a: List<String>, b: List<String>): Int {
            var n = 0
            while (n < a.size && n < b.size && a[a.size - 1 - n] == b[b.size - 1 - n]) n++
            return n
        }
    }
}

object PlaylistPaths {
    @Volatile
    private var cache: Pair<Map<String, MediaItem>, SuffixMatcher<MediaItem>>? = null

    /** Fallback for entries whose exact path isn't in [pathMap] (path → song, as the reader builds it). */
    fun resolve(locations: List<Uri>, pathMap: Map<String, MediaItem>?): MediaItem? {
        if (pathMap.isNullOrEmpty()) return null
        val paths = locations.mapNotNull { if (it.scheme == "file") it.path else null }
        if (paths.isEmpty()) return null
        val matcher = cache?.takeIf { it.first === pathMap }?.second
            ?: SuffixMatcher(pathMap).also { cache = pathMap to it }
        return paths.firstNotNullOfOrNull { matcher.find(it) }
    }
}
