package com.pocketbotwin.adapter.ring

import java.nio.ByteBuffer
import java.nio.ByteOrder

data class RingMetricValue(
    val name: String, val value: Double, val unit: String?, val statistic: String,
    val qualified: Boolean, val qualification: String,
)
data class RingMetricRecord(
    val feature: Int, val sourceId: String?, val startTimeMillis: Long, val endTimeMillis: Long,
    val offsetSeconds: Int?, val updatedTimeMillis: Long?, val values: List<RingMetricValue>,
    val flags: Map<String, Long> = emptyMap(), val decoderVersion: String = RingMetricDecoder.VERSION,
)
data class RingMetricDecodeResult(val records: List<RingMetricRecord>, val issues: List<String>)

/** Pure, bounded decoding of one stripped history group body. Structural failure is atomic.
 * Qualification means the field/unit is established, not that sensor accuracy has been validated.
 * Unqualified values are diagnostic only and must never enter charts or aggregates.
 */
object RingMetricDecoder {
    const val VERSION = "ring-metrics-3"
    private const val EPOCH = 631152000000L
    fun decode(feature: Int, payload: ByteArray): RingMetricDecodeResult = try {
        require(payload.size in 1..4 * 1024 * 1024) { "Invalid body size" }
        require(feature in setOf(7, 0x0a, 0x13, 0x95, 0x96, 0xe1)) { "Unsupported feature 0x${feature.toString(16)}" }
        parse(feature, payload)
    } catch (e: IllegalArgumentException) {
        RingMetricDecodeResult(emptyList(), listOf(e.message ?: "Malformed metric body"))
    }

    private class Reader(private val bytes: ByteArray) {
        private var p = 0
        val remaining get() = bytes.size - p
        fun take(n: Int): ByteArray { require(n >= 0 && n <= remaining) { "Truncated metric at $p" }; return bytes.copyOfRange(p, p + n).also { p += n } }
        fun byte() = take(1)[0].toInt() and 255
        fun uint() = ByteBuffer.wrap(take(4)).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
        fun float() = Float.fromBits(uint().toInt()).toDouble()
        fun block(stride: Int): Reader { val n = uint(); require(n <= remaining && n % stride == 0L) { "Invalid metric array length" }; return Reader(take(n.toInt())) }
        fun time(): Long? = uint().let { if (it == 0L || it == 0xffffffffL) null else EPOCH + it * 1000 }
    }
    private data class Bin(val start: Long?, val end: Long?, val values: List<RingMetricValue>, val flags: Map<String, Long> = emptyMap(), val minute: Int? = null)
    private fun parse(feature: Int, bytes: ByteArray): RingMetricDecodeResult {
        val r = Reader(bytes); val seen = mutableSetOf<Int>(); val issues = mutableListOf<String>()
        var start: Long? = null; var end: Long? = null; var updated: Long? = null; var offset: Int? = null; var id: String? = null
        val bins = mutableListOf<Bin>(); val summary = mutableListOf<RingMetricValue>(); val flags = mutableMapOf<String, Long>()
        fun value(name: String, n: Double, unit: String? = null, statistic: String = "reported", qualified: Boolean = false, reason: String = "Unit or quality semantics not validated"): List<RingMetricValue> {
            if (!n.isFinite() || n == 4294967295.0) { issues += "$name missing or sentinel"; return emptyList() }
            return listOf(RingMetricValue(name, n, unit, statistic, qualified, reason))
        }
        fun heart(name: String, n: Int): List<RingMetricValue> = if(n in 1..254) value(name, n.toDouble(), "bpm", "reported", true, "Ring-reported history; signal quality unverified") else { issues += "$name absent or unsupported encoding"; emptyList() }
        fun physiological(name: String, n: Double, unit: String): List<RingMetricValue> = value(
            name, n, unit, "experimental_ring_bin", n > 0.0 && n.isFinite(),
            if(n > 0.0) "Experimental ring bin; unit corroborated by Health consumer and UI; sensor accuracy unverified; not Samsung processed nightly average"
            else "Nonpositive ring bin retained for diagnostics; missing/invalid semantics unresolved",
        )
        while (r.remaining > 0) {
            val tag = r.byte(); require(seen.add(tag)) { "Duplicate metric field 0x${tag.toString(16)}" }
            when (tag) {
                1 -> start = r.time()
                2 -> end = r.time()
                3 -> { val millis = r.uint().toInt(); require(millis % 1000 == 0 && millis in -64800000..64800000) { "Invalid UTC offset" }; offset = millis / 1000 }
                5 -> updated = r.time()
                0x75 -> id = RingHistoryCodec.uuid(r.take(16))
                else -> when (feature) {
                    0x0a -> when(tag) {
                        0x20, 0x21, 0x22 -> summary += heart(when(tag) {0x20 -> "heart_rate"; 0x21 -> "heart_rate_min"; else -> "heart_rate_max"}, r.byte())
                        0x23 -> flags["heart_beat_count"] = r.byte().toLong()
                        0x25 -> { val raw = r.take(2); flags["tag_id"] = ((raw[0].toInt() and 255) or ((raw[1].toInt() and 255) shl 8)).toLong() }
                        0x24 -> { val b = r.block(4); require(b.remaining <= 300) { "Excessive archived HR bins" }; while(b.remaining > 0) { val minute = b.byte(); bins += Bin(null, null, heart("heart_rate", b.byte()) + heart("heart_rate_min", b.byte()) + heart("heart_rate_max", b.byte()), minute = minute) } }
                        else -> throw IllegalArgumentException("Unknown archived HR field $tag")
                    }
                    7 -> when (tag) {
                        0x10, 0x14, 0x15 -> { val n = r.uint(); require(n <= Int.MAX_VALUE || n == 0xffffffffL) { "Invalid step count" }; summary += value(when(tag) { 0x10 -> "steps"; 0x14 -> "running_steps"; else -> "walking_steps" }, n.toDouble(), "count", "record_count", true, "Ring-reported count; interval/cumulative merging unverified") }
                        0x11, 0x12, 0x13 -> summary += value(when(tag) {0x11 -> "distance"; 0x12 -> "speed"; else -> "calories"}, r.float())
                        0x16 -> summary += value("duration", r.uint().toDouble())
                        0x17 -> flags["source_version"] = r.byte().toLong()
                        else -> throw IllegalArgumentException("Unknown pedometer field $tag")
                    }
                    0x95, 0x96 -> {
                        require(tag == 0x10) { "Unknown physiological field $tag" }
                        val b = r.block(if (feature == 0x96) 16 else 12)
                        while (b.remaining > 0) {
                            val values = if (feature == 0x96) physiological("sdnn", b.float(), "ms") + physiological("rmssd", b.float(), "ms") else physiological("respiration_rate", b.float(), "breaths/min")
                            bins += Bin(b.time(), b.time(), values)
                        }
                    }
                    0xe1 -> when (tag) {
                        0x10 -> flags["tracked_by"] = r.byte().toLong()
                        0xa5 -> { val b = r.block(16); while(b.remaining > 0) { val s = b.time(); val e = b.time(); bins += Bin(s, e, value("skin_temperature", b.float()) + value("ambient_temperature", b.float())) } }
                        0xa6 -> { val b = r.block(11); while(b.remaining > 0) {
                            val s = b.time(); val e = b.time(); val hr = b.byte(); val raw = b.take(2); val rr = (raw[0].toInt() and 255) or ((raw[1].toInt() and 255) shl 8)
                            val values = (if (hr in 1..254) value("heart_rate", hr.toDouble(), "bpm", "reported", true, "Ring-reported temperature auxiliary HR; signal quality unverified") else emptyList()) + (if(rr in 1..32767) value("rri", rr.toDouble()) else emptyList())
                            bins += Bin(s, e, values)
                        } }
                        else -> throw IllegalArgumentException("Unknown temperature field $tag")
                    }
                    0x13 -> when(tag) {
                        0x60, 0x66, 0x67 -> {
                            val score = r.byte()
                            summary += value(when(tag) { 0x60 -> "stress_score"; 0x66 -> "stress_min"; else -> "stress_max" }, score.toDouble(), "score", qualified = score in 0..100,
                                reason = if(score in 0..100) "Experimental ring algorithm 1 scalar; Health score domain 0..100; sensor accuracy unverified; no categorical interpretation"
                                else "Outside Health score domain 0..100; retained for diagnostics")
                            flags["algorithm"] = 1L
                        }
                        0x61 -> flags["tag_id"] = r.uint()
                        0x62 -> { val b = r.block(6); while(b.remaining > 0) { val minute = b.byte(); val values = value("stress_score", b.byte().toDouble(), "score") + value("stress_max", b.byte().toDouble(), "score") + value("stress_min", b.byte().toDouble(), "score"); bins += Bin(null, null, values, mapOf("flag" to b.byte().toLong(), "level" to b.byte().toLong(), "algorithm" to 1L), minute) } }
                        else -> throw IllegalArgumentException("Unknown stress field $tag")
                    }
                }
            }
            require(bins.size <= 65536) { "Too many metric bins" }
        }
        if(summary.isNotEmpty()) bins.add(0, Bin(start, end, summary.map { if(feature == 7) it else it.copy(statistic = "record_summary") }, mapOf("record_summary" to 1L)))
        val records = bins.mapNotNull { b ->
            val s = b.minute?.let { minute -> start?.plus(minute * 60000L) } ?: b.start
            val e = if(b.minute != null) s?.plus(59000L) else b.end
            if(s == null || e == null || s > e || e - s > 48 * 3600000L || b.values.isEmpty()) { issues += "Missing/invalid bin time or values"; null }
            else RingMetricRecord(feature, id, s, e, offset, updated, b.values, flags + b.flags)
        }
        if(records.isEmpty()) issues += "No usable metric records"
        return RingMetricDecodeResult(records, issues.distinct())
    }
}
