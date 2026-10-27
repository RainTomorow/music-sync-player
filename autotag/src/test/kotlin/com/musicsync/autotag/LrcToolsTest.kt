package com.musicsync.autotag

import kotlin.test.Test
import kotlin.test.assertEquals

class LrcToolsTest {
    private val lrc = "[ar:Someone]\n[00:01.50]One\n[00:02.5]Two\n[01:00.00][01:30.25]Chorus"

    @Test
    fun shiftMovesEveryStampAndKeepsMetadata() {
        assertEquals("[ar:Someone]\n[00:02.00]One\n[00:03.00]Two\n[01:00.50][01:30.75]Chorus", shiftLrc(lrc, 500))
        assertEquals("[00:00.00]One", shiftLrc("[00:00.20]One", -500))
    }

    @Test
    fun linesAreSortedByTime() {
        assertEquals(listOf(1500L to "One", 2500L to "Two", 60000L to "Chorus", 90250L to "Chorus"), lrcLines(lrc))
        assertEquals(90250L, lastStampMs(lrc))
    }

    @Test
    fun stampLineSetsOrReplacesTheStamp() {
        val text = "First\n\n[00:09.00]Second"
        assertEquals("[00:04.20]First\n\n[00:09.00]Second", stampLine(text, 0, 4200))
        assertEquals("First\n\n[01:02.03]Second", stampLine(text, 1, 62030))
    }
}
