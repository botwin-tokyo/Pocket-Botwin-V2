package com.pocketbotwin.adapter.ring

data class RingBatteryReport(val percent:Int?,val charging:Boolean?,val casePercent:Int?,val caseCharging:Boolean?)

/** PacketParser.parseData: battery tags 5/6, case 7/8. Unknown sentinels stay unknown. */
object RingStatusDecoder {
    fun battery(packet:ByteArray):RingBatteryReport? {
        val b=packet.map {it.toInt() and 255}
        if(b.size !in listOf(7,11) || b.take(3)!=listOf(11,11,2))return null
        val fields=mutableMapOf<Int,Int>()
        for(i in 3 until b.size step 2) {
            if(b[i] !in 5..8 || fields.put(b[i],b[i+1])!=null)return null
        }
        if(!fields.keys.containsAll(listOf(5,6)))return null
        fun charge(tag:Int)=when(fields[tag]){0->false;1->true;else->null}
        return RingBatteryReport(fields[5]?.takeIf {it in 0..100},charge(6),
            fields[7]?.takeIf {it in 0..100},charge(8))
    }
    /** First watch-info field only, whose length is explicit; no guesses about following fields. */
    fun firmware(packet:ByteArray):String? {
        val b=packet.map {it.toInt() and 255}
        if(b.size<5 || b.take(4)!=listOf(1,1,0x41,1))return null
        val length=b[4]
        if(length !in 1..40 || b.size<5+length)return null
        return packet.copyOfRange(5,5+length).takeIf {it.all {c->c.toInt() in 32..126}}?.toString(Charsets.US_ASCII)
    }
}
