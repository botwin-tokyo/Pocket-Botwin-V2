package com.pocketbotwin.adapter.scale
import org.junit.Assert.*
import org.junit.Test
class QnStartupInboxTest {
    private val address="AA:BB:CC:DD:EE:FF"
    private val hello=ScaleFrameCodec.encode(0x12,255,255,238,221,204,187,170,3,3,5,0,0,5,7)
    private val profile=ScaleFrameCodec.encode(0x14,255,0,0,1,0,0,0,0)
    @Test fun duplicateGreetingDoesNotAbortAndEarlyMeasurementSurvivesSetup() {
        val inbox=QnStartupInbox(address,255)
        assertFalse(inbox.accept(QnStartupInbox.Reply.PROFILE,hello,1))
        val progress=ScaleFrameCodec.encode(0x10,255,0x1b,0x58,17,0,0,0,0)
        assertFalse(inbox.accept(QnStartupInbox.Reply.PROFILE,progress,2))
        assertTrue(inbox.accept(QnStartupInbox.Reply.PROFILE,profile,3))
        assertFalse(inbox.accept(QnStartupInbox.Reply.CLOCK,hello,4))
        val complete=ScaleFrameCodec.encode(0x10,255,0x1b,0x58,1,1,0xf4,1,0xf0)
        assertFalse(inbox.accept(QnStartupInbox.Reply.CLOCK,complete,5))
        assertTrue(inbox.accept(QnStartupInbox.Reply.CLOCK,byteArrayOf(0x21,4,255.toByte(),1,0x25),6))
        val decoder=ScaleProtocolSession(ScaleProtocolConfig(ScaleProtocolFamily.MAIN))
        decoder.accept(hello,1)
        val first=inbox.poll()!!;assertEquals(2L,first.at);assertFalse((decoder.accept(first.bytes,first.at) as ScaleProtocolEvent.Weight).complete)
        val last=inbox.poll()!!;val result=decoder.accept(last.bytes,last.at) as ScaleProtocolEvent.Weight
        assertTrue(result.complete);assertEquals(70.0,result.kilograms,0.0);assertEquals(500,result.resistance50);assertNull(inbox.poll())
    }
    @Test fun counterThreeAndFinalOnlyReplyArePreserved() {
        val changed=ScaleFrameCodec.encode(0x12,255,255,238,221,204,187,170,3,3,5,0,3,5,7)
        val inbox=QnStartupInbox(address,255)
        assertFalse(inbox.accept(QnStartupInbox.Reply.PROFILE,changed,1))
        assertTrue(inbox.accept(QnStartupInbox.Reply.PROFILE,profile,2))
        val complete=ScaleFrameCodec.encode(0x10,255,0x1b,0x58,1,1,0xf4,1,0xf0)
        assertFalse(inbox.accept(QnStartupInbox.Reply.CLOCK,complete,3))
        val decoder=ScaleProtocolSession(ScaleProtocolConfig(ScaleProtocolFamily.MAIN))
        decoder.accept(changed,1)
        val packet=inbox.poll()!!
        assertTrue((decoder.accept(packet.bytes,packet.at) as ScaleProtocolEvent.Weight).complete)
    }
    @Test(expected=IllegalArgumentException::class) fun differentDeviceGreetingRejected() {
        QnStartupInbox("00:00:00:00:00:00",255).accept(QnStartupInbox.Reply.PROFILE,hello,1)
    }
}
