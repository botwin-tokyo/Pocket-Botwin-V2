package com.pocketbotwin.adapter.ring

import java.nio.ByteBuffer
import java.nio.ByteOrder

data class RingSleepBin(val motion: List<Long>, val intervals: List<List<Int>>)
data class RingRawSleep(val sleepId:String?,val dataId:String?,val updated:Long?,val version:Int?,val bins:List<RingSleepBin>,val original:ByteArray)
/** Original per-feature body; semantic decoding is independent of transport acknowledgement. */
data class RingHistoryRecord(val feature:Int,val body:ByteArray)
data class RingHistoryBatch(val sequence:Int?,val summaries:List<Pair<RingSleepSummary,ByteArray>>,val rawSleep:List<RingRawSleep>,
    val lastChunk:Boolean?,val lastSyncSeconds:Long?,val features:List<Int>,val records:List<RingHistoryRecord> = emptyList())

/** Strict structural decoder; unknown feature lengths fail without acknowledging the payload. */
object RingHistoryCodec {
    fun wireTime(unixMillis:Long):Long = ((unixMillis-631152000000L)/1000).also {require(unixMillis>=631152000000L && it<=0xffffffffL)}
    private fun info(cursor:Long,start:Long=0,end:Long=0):ByteArray {
        require(listOf(cursor,start,end).all {it in 0..0xffffffffL})
        return ByteBuffer.allocate(27).order(ByteOrder.LITTLE_ENDIAN).put(5).put(25)
            .put(1).put(0).put(2).putShort(0).put(3).put(4).put(0x33).put(4).putInt(cursor.toInt())
            .put(5).putInt(start.toInt()).put(6).putInt(end.toInt()).put(7).put(1).array()
    }
    private fun seq(sequence:Int):ByteArray {require(sequence in 0..65535);return byteArrayOf(0xe0.toByte(),sequence.toByte(),(sequence ushr 8).toByte())}
    private val channel=byteArrayOf(10,10)
    fun request(sequence:Int,cursor:Long)=channel+byteArrayOf(3)+seq(sequence)+info(cursor)
    fun requestSync(sequence:Int,cursor:Long,start:Long,end:Long)=channel+byteArrayOf(0x82.toByte(),2)+seq(sequence)+info(cursor,start,end)
    fun acceptSync(sequence:Int,cursor:Long)=channel+byteArrayOf(0x42,3)+seq(sequence)+byteArrayOf(4,2,1,1)+info(cursor)
    fun acceptRequest(sequence:Int,cursor:Long)=channel+byteArrayOf(0x43)+seq(sequence)+byteArrayOf(4,2,1,1)+info(cursor)

    data class Control(val type:Int,val sequence:Int,val success:Boolean?,val cursor:Long?)
    fun control(payload:ByteArray):Control? {
        if(payload.isEmpty() || (payload[0].toInt() and 255) !in listOf(3,0x43,0xc2))return null
        val r=Reader(payload);val type=r.byte();if(type==0xc2)require(r.byte()==3)
        require(r.byte()==0xe0);val s=r.take(2);val sequence=(s[0].toInt() and 255) or ((s[1].toInt() and 255) shl 8)
        var success:Boolean?=null;var cursor:Long?=null
        while(r.remaining>0)when(val tag=r.byte()) {
            4->{require(r.byte()==2 && r.byte()==1);success=r.byte()==1}
            5->{val info=Reader(r.take(r.byte()));while(info.remaining>0)when(val f=info.byte()) {
                1->info.take(1);2,3->info.take(2);4->cursor=info.uint();5,6,8->info.take(4);7->info.take(1)
                else->throw IllegalArgumentException("Unknown control info $f")
            }}
            else->throw IllegalArgumentException("Unknown control tag $tag")
        }
        return Control(type,sequence,success,cursor)
    }
    private class Reader(val bytes:ByteArray) {
        var pos=0
        val remaining get()=bytes.size-pos
        fun take(n:Int):ByteArray {require(n>=0 && n<=remaining){"Truncated history record at $pos"};return bytes.copyOfRange(pos,pos+n).also{pos+=n}}
        fun byte()=take(1)[0].toInt() and 255
        fun uint()=ByteBuffer.wrap(take(4)).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
        fun length():Int=uint().also {require(it<=4*1024*1024)}.toInt()
    }
    fun uuid(bytes:ByteArray):String {
        require(bytes.size==16)
        val hex=bytes.reversedArray().joinToString(""){"%02x".format(it)}
        return "${hex.take(8)}-${hex.substring(8,12)}-${hex.substring(12,16)}-${hex.substring(16,20)}-${hex.substring(20)}"
    }
    private fun time(seconds:Long)=if(seconds==0L)0 else seconds*1000+631152000000L
    fun rawSleep(bytes:ByteArray):RingRawSleep {
        val r=Reader(bytes);var sleep:String?=null;var id:String?=null;var updated:Long?=null;var version:Int?=null
        val bins=mutableListOf<RingSleepBin>();val tags=mutableSetOf<Int>()
        while(r.remaining>0) {
            val tag=r.byte();require(tags.add(tag)){"Duplicate raw sleep tag"}
            when(tag) {
                5->updated=time(r.uint());0x53->sleep=uuid(r.take(16));0x75->id=uuid(r.take(16))
                0xad->{
                    val count=r.byte();require(count in 1..32)
                    version=if(count==7)1 else 2
                    val body=Reader(r.take(r.length()))
                    while(body.remaining>0) {
                        require(bins.size<5760){"Too many sleep bins"}
                        val motion=List(count){body.uint()}
                        val intervals=List(body.byte()) {
                            val quality=body.byte()
                            val value=ByteBuffer.wrap(body.take(2)).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
                            listOf(1,quality,value)
                        }
                        bins+=RingSleepBin(motion,intervals)
                    }
                }
                else->throw IllegalArgumentException("Unknown raw sleep tag $tag")
            }
        }
        return RingRawSleep(sleep,id,updated,version,bins,bytes.copyOf())
    }
    fun decode(bytes:ByteArray):RingHistoryBatch {
        require(bytes.size in 2..4*1024*1024)
        val r=Reader(bytes)
        require(r.byte()==0x82){"Not an observed consolidated sync message"}
        val count=r.byte();var sequence:Int?=null;var last:Boolean?=null;var cursor:Long?=null
        val summaries=mutableListOf<Pair<RingSleepSummary,ByteArray>>()
        val raw=mutableListOf<RingRawSleep>();val features=mutableListOf<Int>()
        val records=mutableListOf<RingHistoryRecord>()
        repeat(count) {
            val tag=r.byte();features+=tag
            when(tag) {
                0xe0->{require(sequence==null);val value=r.take(2);sequence=(value[0].toInt() and 255) or ((value[1].toInt() and 255) shl 8)}
                5->{
                    val info=Reader(r.take(r.byte()))
                    while(info.remaining>0)when(val field=info.byte()) {
                        1->info.take(1);2,3->info.take(2);4->cursor=info.uint();5,6,8->info.take(4)
                        7->last=info.byte()!=0
                        else->throw IllegalArgumentException("Unknown device info field $field")
                    }
                }
                7,0x10->{
                    do {
                        val more=r.byte();require(more in 0..1)
                        val start=r.pos
                        repeat(if(tag==7)12 else 10) {
                            val field=r.byte()
                            val width=if(tag==7)when(field){1,2,3,5,0x10,0x11,0x12,0x13,0x14,0x15,0x16->4;0x17->1;else->error("Unknown pedometer field $field")}
                            else when(field){1,2,3,5,0x50,0x57,0x58,0x59->4;0x51->1;0x75->16;else->error("Unknown summary field $field")}
                            r.take(width)
                        }
                        if(tag==0x10) {val body=bytes.copyOfRange(start,r.pos);summaries+=SleepHistoryDecoder.summary(body) to body}
                        else records+=RingHistoryRecord(tag,bytes.copyOfRange(start,r.pos))
                    }while(more!=0)
                }
                // E1 skin temperature / E2 oxygen saturation use the same has-next + u32-length envelope.
                // Preserve their complete bytes in the original archive; do not invent normalized metrics.
                // 0x0c EXERCISE_AUTO envelope confirmed in Samsung consolidated-parser smali.
                // Preserve it for qualification; this does not assert a running firmware detector.
                0x0a,0x0c,0x13,0x14,0x94,0x95,0x96,0xe1,0xe2,0xe3->{
                    do {
                        val more=r.byte();require(more in 0..1)
                        val body=r.take(r.length())
                        if(tag==0xe3)raw+=rawSleep(body)
                        else records+=RingHistoryRecord(tag,body)
                    }while(more!=0)
                }
                else->throw IllegalArgumentException("Unsupported history feature $tag at ${r.pos-1}")
            }
        }
        require(r.remaining==0){"Trailing history bytes"}
        return RingHistoryBatch(sequence,summaries,raw,last,cursor,features,records)
    }
}
