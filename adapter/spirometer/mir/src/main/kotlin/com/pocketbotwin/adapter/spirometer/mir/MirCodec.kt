package com.pocketbotwin.adapter.spirometer.mir

/** G1 FVC Plus profile recovered from MIR SPIROBANK 2.5.3. Not a firmware/configuration API. */
object MirCodec {
    const val FRAME_SIZE=18
    const val SERVICE="7f04f3f0-b665-11e3-a5e2-0800200c9a66"
    const val COMMAND="92b403f0-b665-11e3-a5e2-0800200c9a66"
    const val NOTIFY="7d32c0f0-bef5-11e3-b1b6-0800200c9a66"
    const val STEP="f9f84152-b667-11e3-a5e2-0800200c9a66"
    const val STATUS="2d417c80-b667-11e3-a5e2-0800200c9a66"
    const val INFO_SERVICE="0000180a-0000-1000-8000-00805f9b34fb"
    const val MODEL="00002a24-0000-1000-8000-00805f9b34fb"
    const val FIRMWARE="00002a26-0000-1000-8000-00805f9b34fb"
    const val SOFTWARE="00002a28-0000-1000-8000-00805f9b34fb"
    const val BATTERY_SERVICE="0000180f-0000-1000-8000-00805f9b34fb"
    const val BATTERY="00002a19-0000-1000-8000-00805f9b34fb"
    const val CCCD="00002902-0000-1000-8000-00805f9b34fb"
    fun checksum(bytes:ByteArray)=bytes.dropLast(1).sumOf {it.toInt() and 255}.and(255)
    fun valid(bytes:ByteArray)=bytes.size==FRAME_SIZE&&checksum(bytes)==(bytes.last().toInt() and 255)
    private fun packet(opcode:Int,measurement:Boolean=false,turbine:MirTurbine?=null)=ByteArray(FRAME_SIZE).also {
        it[1]=opcode.toByte()
        if(measurement){it[2]=0xff.toByte();it[3]=0xff.toByte();it[4]=1}
        if(turbine!=null){it[14]=25;it[15]=turbine.flag.toByte()}
        it[17]=checksum(it).toByte()
    }
    fun queryFeatures()=packet(0xb6)
    fun startFvcPlus(turbine:MirTurbine)=packet(0x18,true,turbine)
    fun stop()=packet(0x1b,true)
    fun u16(b:ByteArray,offset:Int)=((b[offset].toInt() and 255) shl 8) or (b[offset+1].toInt() and 255)
    fun signed16(b:ByteArray,offset:Int)=u16(b,offset).let {if(it>=32768)it-65536 else it}
    fun featureEnabled(frame:ByteArray):Boolean {
        require(valid(frame)&&(frame[1].toInt() and 255)==0xb6){"Invalid feature response"}
        val bits=u16(frame,7)
        return bits and 0x8000==0&&bits and 1!=0
    }
    fun candidate(address:String,name:String,rssi:Int):MirCandidate? {
        val match=Regex("^SM[-*](001|002|005|009)(.+)$").matchEntire(name.replace(" ",""))?:return null
        val serial=match.groupValues[2]
        if(serial.isBlank()||serial.length>32)return null
        return MirCandidate(address,name,serial,match.groupValues[1].toInt().toString(),rssi)
    }
    fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02X".format(it.toInt() and 255)}
}

/** ATT notifications may split or combine fixed G1 frames. Corruption is reported, never hidden. */
class MirFrameAssembler(private val onFault:(String)->Unit) {
    private var pending=byteArrayOf()
    fun reset(){pending=byteArrayOf()}
    fun append(bytes:ByteArray):List<ByteArray> {
        if(bytes.isEmpty())return emptyList()
        if(bytes.size>512){pending=byteArrayOf();onFault("Oversized notification rejected");return emptyList()}
        pending+=bytes
        val result=mutableListOf<ByteArray>()
        var corrupt=false
        while(pending.size>=MirCodec.FRAME_SIZE) {
            val candidate=pending.copyOfRange(0,MirCodec.FRAME_SIZE)
            if(MirCodec.valid(candidate)){result+=candidate;pending=pending.copyOfRange(MirCodec.FRAME_SIZE,pending.size)}
            else {corrupt=true;pending=pending.copyOfRange(1,pending.size)}
        }
        if(corrupt)onFault("Invalid checksum or framing; samples may be missing")
        return result
    }
    fun finish(){if(pending.isNotEmpty()){onFault("Truncated notification at end of capture");pending=byteArrayOf()}}
}
