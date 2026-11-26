package com.pocketbotwin.core.network
import org.junit.Assert.*
import org.junit.Test
class SseDecoderTest {
 @Test fun multilineAndComments() { val d=SseDecoder();assertNull(d.line(": keepalive"));d.line("event: update");d.line("id: 4");d.line("data: hello");d.line("data: world");assertEquals(SseFrame("update","4","hello\nworld"),d.line(""));assertNull(d.line("")) }
 @Test(expected=IllegalArgumentException::class) fun oversizedFailsClosed() { SseDecoder(5).line("data: too long") }
 @Test fun nulIdIgnored() { val d=SseDecoder();d.line("id: bad\u0000id");d.line("data: text");assertNull(d.line("")?.id) }
}
