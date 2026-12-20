package com.musicsync.tagio

import java.io.File

/** Text-level edits of .m3u/.m3u8 playlists that leave everything else in the file untouched. */
object M3uText {
    fun normalize(file: File): String = file.absoluteFile.toPath().normalize().toString()

    /**
     * [text] without the entries that point at [deleted] (normalized absolute paths), or null when
     * nothing was removed. Track lines are absolute, relative to [base], or file:// uris; header
     * lines before the first entry are kept, and the original line endings are preserved.
     */
    fun removeEntries(text: String, base: File, deleted: Set<String>): String? {
        val newline = if (text.contains("\r\n")) "\r\n" else "\n"
        val endsWithNewline = text.endsWith("\n")
        val lines = text.split(newline).let { if (endsWithNewline) it.dropLast(1) else it }
        val kept = ArrayList<String>(lines.size)
        val pending = ArrayList<String>()
        var seenEntry = false
        var removed = false
        for (line in lines) {
            val t = line.trim()
            if (t.isEmpty() || t.startsWith("#")) {
                // Lines before the first entry that aren't #EXTINF are the playlist's header.
                if (!seenEntry && pending.isEmpty() && !t.startsWith("#EXTINF", ignoreCase = true)) kept.add(line)
                else pending.add(line)
                continue
            }
            seenEntry = true
            if (pointsAt(t, base) in deleted) {
                removed = true
            } else {
                kept.addAll(pending)
                kept.add(line)
            }
            pending.clear()
        }
        kept.addAll(pending)
        if (!removed) return null
        return kept.joinToString(newline) + if (endsWithNewline) newline else ""
    }

    private fun pointsAt(line: String, base: File): String {
        val path = if (line.startsWith("file:", ignoreCase = true))
            runCatching { java.net.URI(line).path }.getOrNull() ?: line.substringAfter(':')
        else line.replace('\\', '/')
        val f = File(path)
        return normalize(if (f.isAbsolute) f else File(base, path))
    }
}
