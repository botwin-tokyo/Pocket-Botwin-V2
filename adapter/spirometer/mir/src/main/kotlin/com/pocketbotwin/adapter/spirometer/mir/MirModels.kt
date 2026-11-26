package com.pocketbotwin.adapter.spirometer.mir

data class MirCandidate(val address:String,val name:String,val serial:String,val protocol:String,val rssi:Int)
data class MirDevice(val address:String,val name:String,val serial:String,val model:String,val firmware:String,val software:String,
    val battery:Int?,val volumeStepMl:Int,val protocol:String,val fvcPlusEnabled:Boolean,val checkedAt:Long=System.currentTimeMillis())
enum class MirTurbine(val flag:Int) { REUSABLE(0), DISPOSABLE(1) }
/** Flow-volume x=L/y=L/s; volume-time x=seconds/y=L. No timing synthesized from UI refreshes. */
data class MirPoint(val x:Double,val y:Double)
data class MirPacket(val receivedAt:Long,val hex:String)
data class MirTrial(val id:String,val startedAt:Long,val endedAt:Long?=null,
    val metrics:Map<String,Double> = emptyMap(),val flowVolume:List<MirPoint> = emptyList(),val volumeTime:List<MirPoint> = emptyList(),
    val rawPackets:List<MirPacket> = emptyList(),val warnings:List<String> = emptyList(),val complete:Boolean=false,
    val qualityCode:Int?=null,val decoderVersion:String="mir-g1-v1",val curveProvenance:String="SDK reconstruction; live acceptance pending")
data class MirState(val device:MirDevice?=null,val candidates:List<MirCandidate> = emptyList(),val status:String="Disconnected",
    val recording:Boolean=false,val trials:List<MirTrial> = emptyList(),val currentTrial:MirTrial?=null,val error:String?=null,val scanning:Boolean=false,val captureAccepted:Boolean=false)
