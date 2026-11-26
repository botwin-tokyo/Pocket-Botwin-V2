package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable

/** A sensor-reported statistic, never a clinical interpretation or inferred zero. */
@Serializable data class HealthMetricObservation(
    val identity:String, val kind:String, val value:Double, val unit:String?,
    val start:Long, val end:Long, val offsetSeconds:Int?, val device:String,
    val sourceId:String?, val statistic:String, val qualified:Boolean, val qualification:String,
    val decoderVersion:String, val rawDigest:String, val flags:Map<String,Long> = emptyMap(),
) {
    fun validate() {
        require(identity.length in 1..200 && kind.length in 1..80 && value.isFinite())
        require(start>0 && end>=start && end-start<=48L*3600000)
        require(offsetSeconds==null || offsetSeconds in -64800..64800)
        require(device.length in 1..200 && decoderVersion.length in 1..100)
        require(rawDigest.matches(Regex("[a-f0-9]{64}")))
        require(unit==null || unit.length<=40)
        require(qualification.length<=1000 && flags.size<=32)
    }
}

data class MetricReceipt(val key:String,val feature:Int,val decoderVersion:String,val status:String,val reason:String,val receivedAt:Long)
data class HealthMetricRange(val observations:List<HealthMetricObservation> = emptyList(),val total:Long = 0)
