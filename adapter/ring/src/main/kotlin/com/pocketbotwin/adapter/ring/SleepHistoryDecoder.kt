package com.pocketbotwin.adapter.ring

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Offline reassembly only. Does not send ACKs or imply history retention is qualified.
 * The caller strips the ATT envelope.
 */
class SleepHistoryAssembler(private val maxBytes: Int = 4*1024*1024, private val maxChunks: Int = 10000,
    private val timeoutMillis: Long = 60000) {
    private var output: ByteArrayOutputStream? = null
    private var next = 0
    private var started = 0L
    fun reset() {output=null;next=0;started=0}
    fun accept(packet: ByteArray, elapsed: Long): ByteArray? {
        try {
            require(elapsed>=0 && packet.size>=6) {"Invalid history chunk"}
            require(packet[0].toInt() and 0x3f == 0x3f) {"Not a large history message"}
            val flag=packet[1].toInt() and 3
            val number=ByteBuffer.wrap(packet,2,4).order(ByteOrder.LITTLE_ENDIAN).int
            require(flag in 0..2 && number>=0 && number<maxChunks)
            if(flag==0) {
                require(output==null && number==0) {"Overlapping or invalid first chunk"}
                output=ByteArrayOutputStream();started=elapsed
            }
            val current=requireNotNull(output) {"Missing first chunk"}
            require(elapsed>=started && elapsed-started<=timeoutMillis) {"History transfer expired"}
            require(number==next) {"Missing, duplicate or out-of-order history chunk"}
            require(current.size().toLong()+packet.size-6<=maxBytes) {"History transfer exceeds limit"}
            current.write(packet,6,packet.size-6);next++
            if(flag==2) return current.toByteArray().also {reset()}
            return null
        } catch(e:IllegalArgumentException) {reset();throw e}
    }
}

data class RingSleepSummary(val start:Long?,val end:Long?,val updated:Long?,val offsetRaw:Int?,val uuidHex:String?,
    val efficiency:Float?,val hasSleepData:Int?,val latencyMillis:Long?,val bedtimeDelayMillis:Long?,val wakeDelayMillis:Long?)

/** Strict standalone summary record decoder. Unknown tags fail closed because tag lengths are not generic.
 * Offset remains raw: units and sign semantics require runtime corroboration before creating SleepRecord.
 */
object SleepHistoryDecoder {
    const val VERSION="ring-sleep-summary-static-v1"
    fun summary(bytes:ByteArray):RingSleepSummary {
        require(bytes.size<=4096)
        val b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var start:Long?=null;var end:Long?=null;var update:Long?=null;var offset:Int?=null;var uuid:String?=null
        var efficiency:Float?=null;var has:Int?=null;var latency:Long?=null;var bedDelay:Long?=null;var wakeDelay:Long?=null
        val seen=mutableSetOf<Int>()
        fun uint():Long {require(b.remaining()>=4){"Truncated summary"};return b.int.toLong() and 0xffffffffL}
        fun timestamp():Long {val seconds=uint();return if(seconds==0L)0 else seconds*1000+631152000000L}
        while(b.hasRemaining()) {
            val tag=b.get().toInt() and 255
            require(seen.add(tag)){"Duplicate summary tag"}
            when(tag) {
                1->start=timestamp();2->end=timestamp();5->update=timestamp()
                3->{require(b.remaining()>=4);offset=b.int}
                0x50->{require(b.remaining()>=4);efficiency=b.float;require(efficiency.isFinite())}
                0x51->{require(b.hasRemaining());has=(b.get().toInt() and 255).let {if(it==255)-1 else it}}
                0x75->{require(b.remaining()>=16);val value=ByteArray(16);b.get(value);uuid=value.joinToString(""){"%02x".format(it)}}
                0x57->latency=uint()*1000;0x58->bedDelay=uint()*1000;0x59->wakeDelay=uint()*1000
                else->throw IllegalArgumentException("Unknown sleep summary tag $tag")
            }
        }
        require(seen.isNotEmpty()){"Empty summary"}
        return RingSleepSummary(start,end,update,offset,uuid,efficiency,has,latency,bedDelay,wakeDelay)
    }
}
