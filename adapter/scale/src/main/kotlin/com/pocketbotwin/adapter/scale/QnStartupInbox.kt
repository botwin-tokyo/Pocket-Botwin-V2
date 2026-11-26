package com.pocketbotwin.adapter.scale

/** Notifications may interleave startup replies and live data. Never assume the next frame is an ACK. */
class QnStartupInbox(private val address:String,private val deviceId:Int) {
    enum class Reply { PROFILE, CLOCK }
    data class Packet(val bytes:ByteArray,val at:Long)
    private val pending=ArrayDeque<Packet>()
    fun accept(expected:Reply,bytes:ByteArray,at:Long):Boolean {
        if(expected==Reply.CLOCK && QnScaleSetup.isTimeAcknowledgment(bytes,deviceId))return true
        require(ScaleFrameCodec.validationError(bytes)==null){"Malformed scale setup notification"}
        when(bytes[0].toInt() and 255) {
            0x12->require(QnScaleSetup.qualifiesHello(bytes,address)){"Scale identity changed during setup"}
            0x14->{require(QnScaleSetup.isProfileAcknowledgment(bytes,deviceId)){"Unexpected scale profile response"};if(expected==Reply.PROFILE)return true}
            0x10->{require(pending.size<256){"Scale startup packet queue overflow"};pending.addLast(Packet(bytes.copyOf(),at))}
            else->error("Unexpected scale setup response")
        }
        return false
    }
    fun poll():Packet?=pending.removeFirstOrNull()
}
