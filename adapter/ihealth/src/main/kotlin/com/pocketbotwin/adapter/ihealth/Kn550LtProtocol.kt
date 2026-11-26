package com.pocketbotwin.adapter.ihealth

import java.security.MessageDigest
import java.security.SecureRandom
import java.time.DateTimeException
import java.time.LocalDateTime
import java.util.Locale

/** KN-550LT only. Independently implemented from inspected wire behavior; no vendor SDK or network. */
object Kn550LtProtocol {
    const val SERVICE = "636f6d2e-6a69-7561-6e2e-425041563430"
    const val NOTIFY = "7365642e-6a69-7561-6e2e-425041563430"
    const val WRITE = "7265632e-6a69-7561-6e2e-425041563430"
    const val DEVICE_TYPE = 0xa1
    const val MAX_HISTORY_RECORDS = 240
    const val HANDSHAKE = 0xfa
    const val CHALLENGE = 0xfb
    const val CHALLENGE_RESPONSE = 0xfc
    const val AUTHENTICATED = 0xfd
    const val AUTH_FAILED = 0xfe
    const val MEMORY_COUNT = 0x40
    const val MEMORY_DATA = 0x4a
    const val READ_TIME = 0x62
    const val SET_TIME = 0x21
    // Fixed model protocol material shipped by the vendor, not an account credential.
    private val modelMaterial = byteArrayOf(26,-102,-9,81,-39,91,4,67,88,-99,-16,102,96,118,96,-50)

    data class Response(val command: Int, val payload: ByteArray)
    data class Reading(
        val rawHex: String,
        val rawTimestamp: String,
        val deviceDateTime: LocalDateTime?,
        val systolicMmHg: Int,
        val diastolicMmHg: Int,
        val pulseBpm: Int,
        val timeFlag: Int,
        val bodyMovement: Boolean,
        val cuffLoose: Boolean,
        val irregularHeartbeat: Boolean,
    )

    /** Commands not needed for reading or clock correction are deliberately unavailable. */
    fun frame(command: Int, payload: ByteArray = byteArrayOf(), sequence: Int): ByteArray {
        val expected = when (command) {
            HANDSHAKE -> 16
            CHALLENGE_RESPONSE -> 20
            MEMORY_COUNT, MEMORY_DATA -> 3
            READ_TIME -> 0
            SET_TIME -> 6
            else -> throw IllegalArgumentException("Unsupported monitor command")
        }
        require(payload.size == expected) { "Invalid monitor command payload" }
        require(sequence in 0..255) { "Invalid sequence" }
        if (command == MEMORY_COUNT || command == MEMORY_DATA) {
            require(payload.contentEquals(byteArrayOf(1, 0, 0))) { "Unsupported history selector" }
        }
        if (command == SET_TIME) require(decodeTime(payload) != null) { "Invalid clock value" }
        val body = byteArrayOf(DEVICE_TYPE.toByte(), command.toByte()) + payload
        return byteArrayOf(0xb0.toByte(), (body.size + 2).toByte(), 0, sequence.toByte()) + body +
            byteArrayOf(((sequence + body.sumOf { it.toInt() and 255 }) and 255).toByte())
    }

    /** Strict streaming parser for notification fragments or multiple frames in one notification. */
    class Decoder {
        private var pending = byteArrayOf()
        fun feed(bytes: ByteArray): List<Response> {
            require(bytes.size <= 8192) { "Monitor notification exceeds bounds" }
            pending += bytes
            val responses = mutableListOf<Response>()
            try {
                while (pending.size >= 2) {
                    require(pending[0].u() == 0xa0) { "Unexpected monitor frame header" }
                    val length = pending[1].u() + 3
                    require(length in 7..258) { "Invalid monitor frame length" }
                    if (pending.size < length) break
                    val frame = pending.copyOfRange(0, length)
                    require(frame[4].u() == DEVICE_TYPE) { "Unexpected monitor device type" }
                    require((frame.sliceArray(2 until length - 1).sumOf { it.u() } and 255) == frame.last().u()) {
                        "Monitor response checksum mismatch"
                    }
                    responses += Response(frame[5].u(), frame.copyOfRange(6, length - 1))
                    pending = pending.copyOfRange(length, pending.size)
                }
            } catch (failure: IllegalArgumentException) {
                pending = byteArrayOf()
                throw failure
            }
            return responses
        }
        fun requireComplete() { require(pending.isEmpty()) { "Incomplete monitor response" } }
        fun reset() { pending = byteArrayOf() }
    }

    fun newChallenge(random: SecureRandom = SecureRandom()): ByteArray = ByteArray(16).also {
        random.nextBytes(it)
        for (index in it.indices) it[index] = (it[index].u() and 127).toByte()
    }

    /** Verify the device's proof before returning the 20-byte response payload for command FC. */
    fun challengeResponse(r1: ByteArray, challenge: ByteArray): ByteArray {
        require(r1.size == 16 && challenge.size == 52) { "Unexpected monitor challenge size" }
        val derived = Xxtea.encrypt(challenge.copyOfRange(36, 52), modelMaterial)
        val recovered = Xxtea.decrypt(challenge.copyOfRange(16, 36), derived)
        try {
            require(MessageDigest.isEqual(recovered, r1)) { "Monitor challenge verification failed" }
            return Xxtea.encrypt(challenge.copyOfRange(0, 16), derived)
        } finally { derived.fill(0); recovered.fill(0) }
    }

    fun memoryCount(payload: ByteArray): Int {
        require(payload.size >= 3) { "Truncated monitor history count" }
        val count = payload[1].u() or (payload[2].u() shl 8)
        require(count <= MAX_HISTORY_RECORDS) { "Monitor history count exceeds bounds" }
        return count
    }

    fun decodeHistory(bytes: ByteArray): List<Reading> {
        require(bytes.size % 11 == 0 && bytes.size <= MAX_HISTORY_RECORDS * 11) { "Incomplete or oversized monitor history" }
        return (bytes.indices step 11).map { offset ->
            val record = bytes.copyOfRange(offset, offset + 11)
            val flags = record[10].u()
            Reading(record.joinToString("") { "%02x".format(Locale.ROOT, it.u()) },
                rawTime(record), decodeTime(record.copyOfRange(0, 6)),
                record[6].u() + record[7].u(), record[7].u(), record[8].u(), flags and 3,
                flags and 0x10 != 0, flags and 0x20 != 0, flags and 0x80 != 0)
        }
    }

    fun timePayload(time: LocalDateTime): ByteArray {
        require(time.year in 2000..2099) { "Monitor clock supports years 2000 through 2099" }
        return byteArrayOf((time.year - 2000).toByte(), time.monthValue.toByte(), time.dayOfMonth.toByte(),
            time.hour.toByte(), time.minute.toByte(), time.second.toByte())
    }

    /** Null means invalid device fields. A valid calendar value does not establish a correct clock. */
    fun decodeClockResponse(payload: ByteArray): LocalDateTime? =
        if (payload.size >= 6) decodeTime(payload.copyOfRange(0, 6)) else null

    fun decodeTime(payload: ByteArray): LocalDateTime? {
        if (payload.size != 6 || payload[0].u() > 99) return null
        return try { LocalDateTime.of(2000 + payload[0].u(), payload[1].u(), payload[2].u(),
            payload[3].u(), payload[4].u(), payload[5].u()) } catch (_: DateTimeException) { null }
    }
    private fun rawTime(record: ByteArray) = String.format(Locale.ROOT, "%04d-%02d-%02d %02d:%02d:%02d",
        2000 + record[0].u(), record[1].u(), record[2].u(), record[3].u(), record[4].u(), record[5].u())
    private fun Byte.u() = toInt() and 255
}

/** XXTEA2 byte convention used by the KN-550LT local device challenge. */
internal object Xxtea {
    private const val DELTA = -1640531527
    private fun words(bytes: ByteArray, length: Boolean): IntArray {
        val result = IntArray((bytes.size + 3) / 4 + if (length) 1 else 0)
        bytes.indices.forEach { result[it / 4] = result[it / 4] or ((bytes[it].toInt() and 255) shl ((it % 4) * 8)) }
        if (length) result[result.lastIndex] = bytes.size
        return result
    }
    private fun bytes(words: IntArray, length: Boolean): ByteArray {
        val maximum = words.size * 4
        val size = if (length) words.last().also { require(it in maximum - 7..maximum - 4) { "Invalid monitor challenge proof" } } else maximum
        return ByteArray(size) { ((words[it / 4] ushr ((it % 4) * 8)) and 255).toByte() }
    }
    private fun mix(sum: Int, y: Int, z: Int, p: Int, e: Int, key: IntArray): Int =
        ((sum xor y) + (key[(p and 3) xor e] xor z)) xor (((z ushr 5) xor (y shl 2)) + ((y ushr 3) xor (z shl 4)))
    fun encrypt(data: ByteArray, key: ByteArray): ByteArray {
        if (data.isEmpty()) return byteArrayOf()
        val v = words(data, true); val k = words(key.copyOf(16), false)
        var z = v.last(); var sum = 0
        repeat(6 + 52 / v.size) {
            sum += DELTA; val e = (sum ushr 2) and 3
            for (p in 0 until v.lastIndex) { v[p] += mix(sum, v[p + 1], z, p, e, k); z = v[p] }
            v[v.lastIndex] += mix(sum, v[0], z, v.lastIndex, e, k); z = v.last()
        }
        return bytes(v, false)
    }
    fun decrypt(data: ByteArray, key: ByteArray): ByteArray {
        if (data.isEmpty()) return byteArrayOf()
        require(data.size >= 8 && data.size % 4 == 0) { "Invalid monitor ciphertext size" }
        val v = words(data, false); val k = words(key.copyOf(16), false)
        var y = v[0]; var sum = (6 + 52 / v.size) * DELTA
        while (sum != 0) {
            val e = (sum ushr 2) and 3
            for (p in v.lastIndex downTo 1) { v[p] -= mix(sum, y, v[p - 1], p, e, k); y = v[p] }
            v[0] -= mix(sum, y, v.last(), 0, e, k); y = v[0]; sum -= DELTA
        }
        return bytes(v, true)
    }
}
