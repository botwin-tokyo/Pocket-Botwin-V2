package com.pocketbotwin.app

import android.content.Context
import com.pocketbotwin.adapter.ring.RingMetricRecord
import com.pocketbotwin.core.model.HealthMetricObservation
import java.security.MessageDigest

/** Temperature-channel qualification; original raw observations stay separate. */
internal object NativeTemperatureMetrics {
    /** Auxiliary HR/RRI absence must not suppress a complete temperature channel. The generic
     * decoder combines channel issues, so compare EVERY original A5 entry before allowing this.
     */
    fun decodeRecords(body:ByteArray):List<RingMetricRecord> {
        val decoded=com.pocketbotwin.adapter.ring.RingMetricDecoder.decode(0xe1,body)
        require(decoded.records.isNotEmpty() && decoded.issues.all { it=="Missing/invalid bin time or values" }) { "Malformed temperature record: ${decoded.issues.joinToString()}" }
        val buffer=java.nio.ByteBuffer.wrap(body).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val originals=mutableListOf<Triple<Long,Long,Float>>()
        val seen=mutableSetOf<Int>()
        fun skip(n:Int) { require(n>=0 && n<=buffer.remaining());buffer.position(buffer.position()+n) }
        while(buffer.hasRemaining()) {
            val tag=buffer.get().toInt() and 255
            require(seen.add(tag))
            when(tag) {
                1,2,3,5 -> skip(4)
                0x75 -> skip(16)
                0x10 -> skip(1)
                0xa5,0xa6 -> {
                    require(buffer.remaining()>=4)
                    val length=buffer.int
                    require(length>=0 && length<=buffer.remaining() && length%(if(tag==0xa5)16 else 11)==0)
                    if(tag==0xa6)skip(length) else repeat(length/16) {
                        val start=buffer.int.toLong() and 0xffffffffL
                        val end=buffer.int.toLong() and 0xffffffffL
                        val value=buffer.float
                        buffer.float // Ambient is a distinct channel, not a native processor input.
                        require(start in 1 until 0xffffffffL && end in start until 0xffffffffL && value.isFinite()) { "Invalid original temperature bin" }
                        originals+=Triple(start*1000+631152000000L,end*1000+631152000000L,value)
                    }
                }
                else -> error("Unsupported temperature field")
            }
        }
        val temperatures=decoded.records.filter { row -> row.values.any { it.name=="skin_temperature" } }
        require(originals.isNotEmpty() && temperatures.size==originals.size) { "Temperature channel lost a bin during decoding" }
        originals.zip(temperatures).forEach { (original,record) ->
            require(original.first==record.startTimeMillis && original.second==record.endTimeMillis &&
                original.third.toBits()==record.values.single { it.name=="skin_temperature" }.value.toFloat().toBits()) { "Temperature channel alignment changed" }
        }
        return decoded.records
    }
    fun observations(context: Context, records: List<RingMetricRecord>, bodyDigest: String, device: String): List<HealthMetricObservation> {
        require(bodyDigest.matches(Regex("[0-9a-f]{64}")) && device.isNotBlank())
        require(records.isNotEmpty() && records.all { it.feature == 0xe1 })
        val bins=records.filter { record -> record.values.any { it.name=="skin_temperature" } }
        require(bins.isNotEmpty() && bins.size<=1440) { "No supported temperature session" }
        require(bins.map { it.sourceId }.distinct().size==1 && bins.map { it.offsetSeconds }.distinct().size==1)
        require(bins.all { it.flags["tracked_by"]?.let { flag -> flag and 16L==16L } == true }) { "Unsupported temperature tracking mode" }
        // The observed ring bins cover inclusive 59-second endpoints at one-minute cadence.
        // Reject gaps/reordering/unknown cadence instead of quietly compressing the native timeline.
        require(bins.all { it.endTimeMillis-it.startTimeMillis==59000L } &&
            bins.zipWithNext().all { (a,b) -> b.startTimeMillis-a.startTimeMillis==60000L }) { "Temperature session is discontinuous or uses unsupported cadence" }
        val raw=bins.map { bin -> bin.values.single { it.name=="skin_temperature" }.value.toFloat() }.toFloatArray()
        val processed=NativeTemperatureProcessor.process(context,raw)
        require(processed.samples.size==bins.size)
        return bins.mapIndexedNotNull { index,bin ->
            // Public Samsung skin-temperature data schema uses 10..50 Celsius. Out-of-schema
            // results remain missing; this is not a normal-health range or medical threshold.
            val value=processed.samples[index]?.takeIf { it in 10f..50f } ?: return@mapIndexedNotNull null
            val identity=hash("$device/225/${bin.sourceId ?: bodyDigest}/${bin.startTimeMillis}/${bin.endTimeMillis}/skin_temperature_processed".toByteArray())
            HealthMetricObservation(identity,"skin_temperature_processed",value.toDouble(),"C",bin.startTimeMillis,bin.endTimeMillis,
                bin.offsetSeconds,device,bin.sourceId,"native_minute_filtered",true,
                "Experimental private Samsung-native skin temperature; no personal baseline or core-temperature inference. Prospective reference comparison remains open.",
                NativeTemperatureProcessor.ALGORITHM,bodyDigest,bin.flags+("history_feature" to 225L))
        }
    }
    private fun hash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
}
