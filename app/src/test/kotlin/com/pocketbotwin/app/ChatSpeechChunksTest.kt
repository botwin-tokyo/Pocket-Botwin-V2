package com.pocketbotwin.app

import org.junit.Test
import org.junit.Assert.*

class ChatSpeechChunksTest {
    @Test fun preservesLongReplyWithoutSplittingSurrogatePairs() {
        val text = "a".repeat(3999) + "😀" + "b".repeat(6000)
        val chunks = speechChunks(text)
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.all { it.length <= 4000 && !Character.isHighSurrogate(it.last()) })
    }
    @Test fun emptyTextDoesNotSynthesize() { assertTrue(speechChunks("  \n").isEmpty()) }
}
