package com.pocketbotwin.adapter.hermes

import java.io.ByteArrayOutputStream

/** Incremental UTF-8 SSE decoder, including split code points, CR/LF and multiline data.
 * EOF never commits an unterminated frame. IDs are interpreted only by the Hermes mapper. */
class SseDecoder(private val maxFrameBytes: Int = 262_144, private val maxLineBytes: Int = 262_144) {
    data class Frame(val event: String?, val id: String?, val data: String)
    private val line = ByteArrayOutputStream()
    private val data = StringBuilder()
    private var event: String? = null
    private var id: String? = null
    private var frameBytes = 0
    private var afterCr = false
    private var first = true
    fun feed(bytes: ByteArray): List<Frame> {
        val frames = mutableListOf<Frame>()
        bytes.forEach { byte ->
            val value = byte.toInt() and 255
            if (afterCr && value == 10) { afterCr = false; return@forEach }
            afterCr = false
            require(++frameBytes <= maxFrameBytes)
            when (value) {
                10, 13 -> { finishLine()?.let(frames::add); afterCr = value == 13 }
                else -> { require(line.size() < maxLineBytes); line.write(value) }
            }
        }
        return frames
    }
    private fun finishLine(): Frame? {
        var text = strictUtf8(line.toByteArray()); line.reset()
        if (first) { text = text.removePrefix("\uFEFF"); first = false }
        if (text.isEmpty()) {
            val result = if (data.isEmpty()) null else Frame(event, id, data.toString().removeSuffix("\n"))
            event = null; id = null; data.clear(); frameBytes = 0
            return result
        }
        if (text.startsWith(':')) return null
        val key = text.substringBefore(':'); val value = text.substringAfter(':', "").removePrefix(" ")
        when (key) { "data" -> data.append(value).append('\n'); "event" -> event = value; "id" -> if ('\u0000' !in value) id = value }
        return null
    }
}
