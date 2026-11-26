package com.pocketbotwin.adapter.tts.remote

import org.junit.Test
import org.junit.Assert.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

class KokoroPcmTest {
    private fun header(samples: Int = 2, gap: Double = 0.0) = """{"type":"chunk","samples":$samples,"sample_rate":24000,"format":"f32","gap_s":$gap}"""
    @Test fun decodesAudioAndSilenceIntoWav() {
        val decoder = KokoroPcm()
        decoder.control(header(gap = 0.001))
        decoder.audio(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putFloat(1f).putFloat(-1f).array())
        assertTrue(decoder.control("""{"type":"done"}"""))
        val wav = decoder.wav()
        assertEquals(44 + 52, wav.size)
        assertEquals("RIFF", wav.take(4).toByteArray().decodeToString())
        assertEquals(32767, ByteBuffer.wrap(wav,44,2).order(ByteOrder.LITTLE_ENDIAN).short.toInt())
    }
    @Test fun rejectsTruncatedAndOutOfOrderFrames() {
        val d = KokoroPcm(); d.control(header())
        assertThrows(IllegalArgumentException::class.java) { d.audio(byteArrayOf(0)) }
        assertThrows(IllegalArgumentException::class.java) { d.control("""{"type":"done"}""") }
    }
    @Test fun rejectsNonfiniteAndOversizedAudio() {
        assertThrows(IllegalArgumentException::class.java) { KokoroPcm().control(header(Int.MAX_VALUE)) }
        val d = KokoroPcm(); d.control(header(1))
        assertThrows(IllegalArgumentException::class.java) { d.audio(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(Float.NaN).array()) }
    }
}
