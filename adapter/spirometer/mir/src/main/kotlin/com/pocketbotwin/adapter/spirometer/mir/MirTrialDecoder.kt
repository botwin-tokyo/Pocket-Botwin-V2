package com.pocketbotwin.adapter.spirometer.mir

import java.util.UUID

/** Stateful, bounded decoder for one user-started G1 FVC Plus maneuver. Raw ATT bytes are retained. */
class MirTrialDecoder(private val stepMl:Int,startedAt:Long,private val id:String=UUID.randomUUID().toString()) {
    private val start=startedAt
    private val packets=mutableListOf<MirPacket>()
    private val metrics=linkedMapOf<String,Double>()
    private val warnings=linkedSetOf<String>()
    private val flow=mutableListOf<Double>()
    private val volumes=mutableListOf<Double>()
    private val sequence=mutableMapOf<Int,Int>()
    private val previous=mutableMapOf<Int,String>()
    private var quality:Int?=null
    private var scalarOne=false;private var scalarTwo=false;private var end:Long?=null
    private var corrupt=false;private var terminal=false;private var trim=0
    private var vext:Double?=null
    val isComplete:Boolean get()=terminal&&scalarOne&&scalarTwo&&!corrupt
    val hasEnded:Boolean get()=end!=null
    val assembler=MirFrameAssembler(::fault)
    fun fault(message:String){warnings+=message;corrupt=true}
    fun interrupt(at:Long,reason:String){assembler.finish();if(end==null)end=at;if(!terminal)fault(reason)}
    fun acceptNotification(bytes:ByteArray,at:Long):MirTrial {
        consumeNotification(bytes,at)
        return snapshot()
    }
    internal fun consumeNotification(bytes:ByteArray,at:Long) {
        if(packets.size>=20_000){fault("Capture limit reached; later notifications were not retained");return}
        packets+=MirPacket(at,MirCodec.hex(bytes))
        assembler.append(bytes).forEach {acceptFrame(it,at)}
    }
    /** Visible for golden/replay tests; live callers use acceptNotification to preserve transport fragments. */
    fun acceptFrame(bytes:ByteArray,at:Long) {
        if(terminal)return
        if(!MirCodec.valid(bytes)){fault("Invalid measurement frame");return}
        val op=bytes[1].toInt() and 255
        val length=bytes[4].toInt() and 255
        if(op in setOf(0x18,0xd3)) {
            if(length>12||length%2!=0){fault("Invalid sample payload length");return}
            val seq=MirCodec.u16(bytes,2)
            if(seq!=65535) {
                val old=sequence[op]
                if(old==seq) {
                    if(previous[op]!=MirCodec.hex(bytes))fault("Conflicting duplicate packet")
                    return
                }
                if(old!=null&&seq!=(old+1)%65535){fault("Missing or out-of-order samples for opcode ${op.toString(16)}");return}
                sequence[op]=seq;previous[op]=MirCodec.hex(bytes)
            }
        }
        when(op) {
            0x18 -> if(MirCodec.u16(bytes,2)!=65535) {
                for(offset in 5 until 5+length step 2) {
                    if(flow.size>=60_000){fault("Flow sample limit reached");break}
                    flow+=MirCodec.signed16(bytes,offset)/100.0
                }
            }
            0xd0 -> {quality=MirCodec.u16(bytes,13);trim=MirCodec.u16(bytes,15);metrics["temperature_c"]=MirCodec.u16(bytes,5).toDouble()}
            0x31 -> {
                metrics["fvc"]=MirCodec.u16(bytes,5)/100.0
                metrics["fev1"]=MirCodec.u16(bytes,7)/100.0
                // Wire PEF is L/s. The app result table/export contract uses L/min.
                metrics["pef"]=MirCodec.u16(bytes,9)/100.0*60.0
                metrics["fef75"]=MirCodec.u16(bytes,11)/100.0
                metrics["fef2575"]=MirCodec.u16(bytes,13)/100.0
                metrics["fet"]=MirCodec.u16(bytes,15)/100.0
                scalarOne=true
            }
            0x32 -> {metrics["fev1_fvc"]=MirCodec.u16(bytes,5)/10.0;metrics["fev6"]=MirCodec.u16(bytes,7)/100.0;metrics["fef25"]=MirCodec.u16(bytes,13)/100.0;metrics["fef50"]=MirCodec.u16(bytes,15)/100.0;scalarTwo=true}
            0x33 -> {vext=MirCodec.u16(bytes,5)/1000.0;metrics["vext"]=vext!!;metrics["fivc"]=MirCodec.u16(bytes,7)/100.0;metrics["pif"]=MirCodec.u16(bytes,13)/100.0}
            0xd3 -> {
                for(offset in 5 until 5+length step 2) {
                    if(volumes.size>=60_000){fault("Volume sample limit reached");break}
                    volumes+=MirCodec.u16(bytes,offset)/100.0
                }
                if(MirCodec.u16(bytes,2)==65535){terminal=true;end=at;if(!scalarOne||!scalarTwo)fault("End marker arrived without all primary measurements")}
            }
        }
    }
    fun snapshot():MirTrial {
        val fv=if(corrupt)emptyList() else flowVolume()
        val vt=if(corrupt)emptyList() else volumeTime()
        val notes=warnings.toMutableList()
        if(terminal&&fv.isEmpty())notes+="No usable flow-volume curve captured"
        if(terminal&&vt.isEmpty())notes+="No usable volume-time curve captured"
        return MirTrial(id,start,end,metrics.toMap(),fv,vt,packets.toList(),notes,isComplete,quality)
    }
    private fun flowVolume():List<MirPoint> {
        val samples=flow.drop(trim.coerceAtMost(flow.size))
        if(samples.isEmpty())return emptyList()
        var inspiration=false
        val selected=samples.takeWhile {f->if(f<0)inspiration=true;!(inspiration&&f>0)}
        val positives=selected.count {it>=0}
        val increment=if(terminal&&metrics["fvc"]!=null&&positives>0)metrics.getValue("fvc")/positives else stepMl/1000.0
        if(increment<=0)return emptyList()
        var volume=0.0
        return selected.map {f->volume+=if(f>=0)increment else -increment;MirPoint(volume,f)}
    }
    private fun volumeTime():List<MirPoint> {
        if(volumes.isEmpty())return emptyList()
        // Align only when the device supplied the extrapolated-volume reference. Do not invent a zero-volume anchor.
        val ref=vext
        val crossing=if(ref!=null)volumes.indexOfFirst {it>ref} else -1
        val zeroIndex=if(crossing>0) {
            val lower=volumes[crossing-1];val upper=volumes[crossing]
            if(upper>lower)crossing-1+(ref!!-lower)/(upper-lower) else 0.0
        } else -1.0
        return volumes.mapIndexed {index,v->MirPoint((index-zeroIndex)*0.1,v)}
    }
}
