package com.pocketbotwin.adapter.tts.android

import org.junit.Assert.*
import org.junit.Test

class SpeechTextChunksTest {
    @Test fun usesBoundedNaturalChunks() {
        val chunks = SpeechTextChunks.split("One sentence. Another sentence. Last one.", 20)
        assertTrue(chunks.all { it.length <= 20 && it.isNotBlank() })
        assertEquals("One sentence. Another sentence. Last one.", chunks.joinToString(" "))
    }
    @Test fun neverSplitsSurrogatePair() {
        val chunks = SpeechTextChunks.split("abc😀def😀ghi", 4)
        assertTrue(chunks.all { it.length <= 4 && !it.last().isHighSurrogate() && !it.first().isLowSurrogate() })
        assertEquals("abc😀def😀ghi", chunks.joinToString(""))
    }
    @Test fun blankTextHasNoPlaybackChunks() { assertTrue(SpeechTextChunks.split("  \n ", 10).isEmpty()) }
}
