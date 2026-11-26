package com.pocketbotwin.adapter.scale

/** Generic SDK wire formats, not an assertion of compatibility with a particular scale. */
enum class ScaleProtocolFamily { CATEGORY_1, CATEGORY_2, MAIN }
enum class ScaleImpedanceEncoding { PLAIN_BIG_ENDIAN, UNSUPPORTED_DEVICE_TRANSFORM }

data class ScaleProtocolConfig(
    val family: ScaleProtocolFamily,
    val initialWeightDivisor: Int? = null,
    val impedanceEncoding: ScaleImpedanceEncoding = ScaleImpedanceEncoding.PLAIN_BIG_ENDIAN,
    val historyEpochSeconds: Long? = null,
) {
    init { require(initialWeightDivisor == null || initialWeightDivisor == 10 || initialWeightDivisor == 100) }
}

sealed interface ScaleProtocolEvent {
    data class Rejected(val reason: String) : ScaleProtocolEvent
    data class Ignored(val opcode: Int) : ScaleProtocolEvent
    data object Duplicate : ScaleProtocolEvent
    data class Hello(val deviceId: Int, val weightDivisor: Int?, val raw: List<Int>) : ScaleProtocolEvent
    data class Weight(
        val kilograms: Double,
        val rawWeight: Int,
        val stable: Boolean,
        val complete: Boolean,
        val resistance50: Int?,
        val resistance500: Int?,
        val rawResistance50: Int?,
        val rawResistance500: Int?,
        val compositionTimingSatisfied: Boolean,
        val receivedAtMillis: Long,
        val raw: List<Int>,
    ) : ScaleProtocolEvent
    data class History(
        val kilograms: Double, val rawWeight: Int,
        val resistance50: Int?, val resistance500: Int?,
        val rawResistance50: Int, val rawResistance500: Int,
        val measuredAtMillis: Long, val rawTimestamp: Long,
        val recordIndex: Int, val recordCount: Int, val raw: List<Int>,
    ) : ScaleProtocolEvent
}

object ScaleFrameCodec {
    fun encode(opcode: Int, vararg payload: Int): ByteArray {
        require(opcode in 0..255 && payload.size <= 252 && payload.all { it in 0..255 })
        val values = listOf(opcode, payload.size + 3) + payload.toList()
        return (values + (values.sum() and 255)).map(Int::toByte).toByteArray()
    }

    fun validationError(frame: ByteArray): String? = when {
        frame.size < 3 -> "Frame is shorter than header and checksum"
        frame.size > 255 -> "Frame exceeds one-byte length"
        (frame[1].toInt() and 255) != frame.size -> "Declared length does not match frame"
        (frame.dropLast(1).sumOf { it.toInt() and 255 } and 255) != (frame.last().toInt() and 255) -> "Checksum mismatch"
        else -> null
    }

    /** ACK construction only; caller must qualify the target before transmitting. */
    fun acknowledgment(deviceId: Int, opcode: Int): ByteArray = encode(0x1f, deviceId, opcode)
}

/** One session per connection. No Bluetooth, vendor algorithm, profile writes or history deletion. */
class ScaleProtocolSession(private val config: ScaleProtocolConfig) {
    private var divisor: Int? = if (config.family == ScaleProtocolFamily.CATEGORY_2) 10 else config.initialWeightDivisor
    private var provisionalRaw: Int? = null
    private var provisionalAt: Long? = null
    private var pending: ScaleProtocolEvent.Weight? = null
    private var completed = false
    private val historySeen = linkedSetOf<String>()

    /** Explicit new weighing boundary if a device does not send provisional samples. */
    fun beginMeasurement() {
        provisionalRaw = null
        provisionalAt = null
        pending = null
        completed = false
    }

    fun accept(frame: ByteArray, receivedAtMillis: Long): ScaleProtocolEvent {
        ScaleFrameCodec.validationError(frame)?.let { return ScaleProtocolEvent.Rejected(it) }
        if (receivedAtMillis < 0) return ScaleProtocolEvent.Rejected("Negative receive timestamp")
        val b = frame.map { it.toInt() and 255 }
        return when (b[0]) {
            0x12 -> hello(b)
            0x10 -> weight(b, receivedAtMillis)
            0x23 -> history(b, receivedAtMillis)
            else -> ScaleProtocolEvent.Ignored(b[0])
        }
    }

    private fun hello(b: List<Int>): ScaleProtocolEvent {
        val minimum = if (config.family == ScaleProtocolFamily.MAIN) 15 else 10
        if (b.size < minimum) return ScaleProtocolEvent.Rejected("Truncated hello")
        if (config.family == ScaleProtocolFamily.MAIN) divisor = if (b[10] and 1 == 1) 100 else 10
        return ScaleProtocolEvent.Hello(b[2], divisor, b)
    }

    private fun weight(b: List<Int>, now: Long): ScaleProtocolEvent {
        if (b.size < 7) return ScaleProtocolEvent.Rejected("Truncated weight header")
        val phase = b[5]
        if (config.family == ScaleProtocolFamily.MAIN && phase in 17..18) {
            val d = divisor ?: return ScaleProtocolEvent.Rejected("Weight precision has not been qualified")
            val rawWeight = u16(b, 3)
            val kg = rawWeight.toDouble() / d
            if (kg <= 0 || kg > 300) return ScaleProtocolEvent.Rejected("Weight outside supported range")
            return ScaleProtocolEvent.Weight(kg, rawWeight, false, false, null, null, null, null, false, now, b)
        }
        if (phase !in 0..2) return ScaleProtocolEvent.Ignored(0x10)
        if (config.family == ScaleProtocolFamily.CATEGORY_2 && phase == 2) return ScaleProtocolEvent.Ignored(0x10)
        val d = divisor ?: return ScaleProtocolEvent.Rejected("Weight precision has not been qualified")
        val rawWeight = u16(b, 3)
        val kg = rawWeight.toDouble() / d
        if (kg <= 0 || kg > 300) return ScaleProtocolEvent.Rejected("Weight outside supported range")
        if (phase == 0) {
            completed = false
            pending = null
            provisionalRaw = rawWeight
            provisionalAt = now
            return ScaleProtocolEvent.Weight(kg, rawWeight, false, false, null, null, null, null, false, now, b)
        }
        if (completed) return ScaleProtocolEvent.Duplicate
        if (config.family == ScaleProtocolFamily.CATEGORY_1 && phase == 2) {
            val saved = pending ?: return ScaleProtocolEvent.Rejected("Completion without stable category-1 sample")
            if (saved.rawWeight != rawWeight) return ScaleProtocolEvent.Rejected("Completion weight changed")
            completed = true
            return saved.copy(complete = true, receivedAtMillis = now, raw = b)
        }
        val minimum = if (config.family == ScaleProtocolFamily.CATEGORY_1) 9 else 11
        if (b.size < minimum) return ScaleProtocolEvent.Rejected("Truncated impedance pairs")
        if (config.impedanceEncoding != ScaleImpedanceEncoding.PLAIN_BIG_ENDIAN) return ScaleProtocolEvent.Rejected("Device impedance transform is not qualified")
        val r50 = u16(b, 6)
        val r500 = if (config.family == ScaleProtocolFamily.CATEGORY_1) r50 else u16(b, 8)
        val valid50 = validResistance(r50)
        val valid500 = validResistance(r500)
        val timing = provisionalRaw == rawWeight && provisionalAt?.let { now >= it && now - it >= 4500 } == true
        val event = ScaleProtocolEvent.Weight(kg, rawWeight, true,
            config.family != ScaleProtocolFamily.CATEGORY_1, valid50, valid500, r50, r500,
            timing, now, b)
        if (pending?.raw == b) return ScaleProtocolEvent.Duplicate
        pending = event
        completed = event.complete
        return event
    }

    private fun history(b: List<Int>, now: Long): ScaleProtocolEvent {
        if (config.family != ScaleProtocolFamily.MAIN) return ScaleProtocolEvent.Ignored(0x23)
        if (b.size < 16) return ScaleProtocolEvent.Rejected("Truncated history")
        if (config.impedanceEncoding != ScaleImpedanceEncoding.PLAIN_BIG_ENDIAN) return ScaleProtocolEvent.Rejected("Device impedance transform is not qualified")
        val epoch = config.historyEpochSeconds ?: return ScaleProtocolEvent.Rejected("History epoch has not been qualified")
        val d = divisor ?: return ScaleProtocolEvent.Rejected("Weight precision has not been qualified")
        val seconds = (0..3).fold(0L) { value, i -> value or (b[5 + i].toLong() shl (8 * i)) }
        val measuredAt = try { Math.multiplyExact(Math.addExact(epoch, seconds), 1000L) }
            catch (_: ArithmeticException) { return ScaleProtocolEvent.Rejected("History timestamp overflow") }
        if (measuredAt < 0 || measuredAt > now || now - measuredAt > 365L * 86400000L) return ScaleProtocolEvent.Rejected("History timestamp outside supported window")
        val rawWeight = u16(b, 9)
        val kg = rawWeight.toDouble() / d
        if (kg <= 0 || kg > 300) return ScaleProtocolEvent.Rejected("History weight outside supported range")
        if (b[3] == 0 || b[4] == 0 || b[4] > b[3]) return ScaleProtocolEvent.Rejected("Invalid history record counters")
        val r50 = u16(b, 11)
        val r500 = u16(b, 13)
        val key = "$seconds:$rawWeight:$r50:$r500"
        if (!historySeen.add(key)) return ScaleProtocolEvent.Duplicate
        if (historySeen.size > 1024) historySeen.remove(historySeen.first())
        return ScaleProtocolEvent.History(kg, rawWeight, validResistance(r50), validResistance(r500),
            r50, r500, measuredAt, seconds, b[4], b[3], b)
    }

    private fun validResistance(value: Int): Int? = value.takeIf {
        it > 0 && (config.family != ScaleProtocolFamily.MAIN || it < 60000)
    }
    private fun u16(b: List<Int>, offset: Int): Int = (b[offset] shl 8) or b[offset + 1]
}
