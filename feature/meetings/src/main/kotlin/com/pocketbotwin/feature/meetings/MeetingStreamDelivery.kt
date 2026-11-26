package com.pocketbotwin.feature.meetings

import com.pocketbotwin.core.contracts.LiveTranscriptionSession
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

internal data class CapturedPcm(val bytes: Long = 0, val finished: Boolean = false)

/** Read the growing recording at the socket's pace. A confirmed segment is the replay boundary. */
internal suspend fun deliverMeetingAudio(
    store: DurableMeetingAudioStore,
    id: String,
    captured: StateFlow<CapturedPcm>,
    open: suspend (suspend (String) -> Unit) -> LiveTranscriptionSession,
    preview: (String) -> Unit,
) {
    var saved = requireNotNull(store.get(id))
    var cursor = saved.transcribedPcmBytes
    while (true) {
        currentCoroutineContext().ensureActive()
        val available = captured.first { it.bytes > cursor || it.finished }
        if (available.finished && available.bytes == cursor) {
            store.completeStream(id)
            return
        }
        check(cursor < available.bytes)
        val start = cursor
        val limit = start + MeetingAudioLimits.SEGMENT_PCM_BYTES
        var text = saved.liveText.take(saved.confirmedTextLength)
        check(saved.retainUntilMillis > System.currentTimeMillis())
        val stream = open { chunk ->
            if (chunk.isNotBlank()) {
                val combined = listOf(text, chunk.trim()).filter(String::isNotEmpty).joinToString("\n")
                require(combined.length <= 80_000)
                text = combined
                store.savePreview(id, start, combined)
                preview(combined)
            }
        }
        try {
            while (cursor < limit) {
                val progress = captured.first { it.bytes >= minOf(cursor + 3_200, limit) || it.finished }
                val count = minOf(progress.bytes - cursor, limit - cursor, 32_000L).toInt()
                if (count == 0) break
                val bytes = store.readPcm(id, cursor, count)
                try { stream.sendPcm(bytes) } finally { bytes.fill(0) }
                cursor += count
            }
            stream.finish()
            store.checkpoint(id, start, cursor, text)
            saved = requireNotNull(store.get(id))
        } finally {
            stream.close()
        }
    }
}
