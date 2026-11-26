package com.pocketbotwin.adapter.v2

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class V2IngestAdapterTest {
    @Test fun selectsCurrentRevisionInsteadOfFirstTranscript() {
        val row=Json.parseToJsonElement("""{"id":"job","acquisition":{"transcribing":{"status":"complete"}},"currentRevisionId":"new","revisions":[{"id":"old","segments":[{"text":"Old"}]},{"id":"new","segments":[{"text":"Reviewed"},{"text":"Transcript"}]}]}""")
        assertEquals("Reviewed\nTranscript",V2IngestAdapter.job(row,"job").text)
        assertThrows(IllegalArgumentException::class.java){V2IngestAdapter.job(row,"foreign")}
    }
}
