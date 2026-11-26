package com.pocketbotwin.adapter.ring

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/** Explicit caller-owned configuration. No user identity, device address or auth policy defaults. */
data class AlphaHandshakeConfiguration(
    val softwareCategory: Int,
    val softwareVersion: Int,
    val authenticationCode: Int,
    val mtuSize: Int,
    val apduSize: Int,
    val configurationCode: Int,
    val manufacturer: String,
    val friendlyName: String,
    val bluetoothAddressField: String,
    val deviceIdentifier: String,
    val productId: String,
    val peerId: String,
    val modelNumber: String,
)

/** Preserves the complete field, including arbitrary bytes after a first NUL in captured packets. */
class AlphaFixedField(bytes: ByteArray) {
    private val retained = bytes.copyOf()
    fun bytes(): ByteArray = retained.copyOf()
    val size: Int get() = retained.size
    fun textBeforeNull(): String {
        val end = retained.indexOf(0).let { if (it < 0) retained.size else it }
        return String(retained, 0, end, StandardCharsets.UTF_8)
    }
    override fun equals(other: Any?): Boolean = other is AlphaFixedField && retained.contentEquals(other.retained)
    override fun hashCode(): Int = retained.contentHashCode()
    override fun toString(): String = "AlphaFixedField($size bytes)"
}

/** Wire fields only: auth codes and advertised sizes are not security/negotiation conclusions. */
data class AlphaHandshake(
    val softwareCategory: Int,
    val softwareVersion: Int,
    val authenticationCode: Int,
    val mtuSize: Int,
    val apduSize: Int,
    val configurationCode: Int,
    val manufacturer: AlphaFixedField,
    val friendlyName: AlphaFixedField,
    val bluetoothAddressField: AlphaFixedField,
    val deviceIdentifier: AlphaFixedField,
    val productId: AlphaFixedField,
    val peerId: AlphaFixedField,
    val modelNumber: AlphaFixedField,
)

/**
 * Pure codecs only; no transport, bonding, connection readiness or automatic sequence ownership.
 *
 * Subscription, handshake and application readiness are separate stages.
 */
object IndependentRingProtocol {
    const val HANDSHAKE_SIZE = 167

    /** Narrow ASCII builder: refuses truncation, embedded NUL and unverified text encodings. */
    fun buildHandshake(configuration: AlphaHandshakeConfiguration): ByteArray = encodeHandshake(
        AlphaHandshake(configuration.softwareCategory, configuration.softwareVersion,
            configuration.authenticationCode, configuration.mtuSize, configuration.apduSize,
            configuration.configurationCode,
            textField(configuration.manufacturer, 32), textField(configuration.friendlyName, 32),
            textField(configuration.bluetoothAddressField, 6), textField(configuration.deviceIdentifier, 16),
            textField(configuration.productId, 16), textField(configuration.peerId, 36),
            textField(configuration.modelNumber, 16)))

    /** Exact 167-byte unprefixed packet. Rejects unknown protocol/version literals and extra bytes. */
    fun parseHandshake(packet: ByteArray): AlphaHandshake {
        require(packet.size == HANDSHAKE_SIZE) { "Handshake must be exactly 167 bytes" }
        val buffer = ByteBuffer.wrap(packet.copyOf()).order(ByteOrder.LITTLE_ENDIAN)
        require(buffer.short.toInt() and 0xffff == HANDSHAKE_SIZE) { "Handshake length field mismatch" }
        repeat(3) { require(buffer.get().toInt() and 0xff == 1) { "Unsupported handshake protocol/version" } }
        val category = buffer.get().toInt() and 0xff
        val version = buffer.get().toInt() and 0xff
        val authentication = buffer.get().toInt() and 0xff
        val mtu = buffer.short.toInt() and 0xffff
        val apdu = buffer.short.toInt() and 0xffff
        val code = buffer.get().toInt() and 0xff
        fun field(width: Int) = AlphaFixedField(ByteArray(width).also { buffer.get(it) })
        return AlphaHandshake(category, version, authentication, mtu, apdu, code,
            field(32), field(32), field(6), field(16), field(16), field(36), field(16))
    }

    /** Re-encodes parsed raw fields without destroying bytes following NULs. */
    fun encodeHandshake(handshake: AlphaHandshake): ByteArray {
        val buffer = ByteBuffer.allocate(HANDSHAKE_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putShort(HANDSHAKE_SIZE.toShort()).put(1).put(1).put(1)
        fun byte(value: Int) { require(value in 0..255) { "Handshake byte out of range" }; buffer.put(value.toByte()) }
        fun short(value: Int) { require(value in 0..65535) { "Handshake UInt16 out of range" }; buffer.putShort(value.toShort()) }
        byte(handshake.softwareCategory); byte(handshake.softwareVersion); byte(handshake.authenticationCode)
        short(handshake.mtuSize); short(handshake.apduSize); byte(handshake.configurationCode)
        fun field(value: AlphaFixedField, width: Int) {
            require(value.size == width) { "Wrong fixed field width: expected $width" }
            buffer.put(value.bytes())
        }
        field(handshake.manufacturer, 32); field(handshake.friendlyName, 32)
        field(handshake.bluetoothAddressField, 6); field(handshake.deviceIdentifier, 16)
        field(handshake.productId, 16); field(handshake.peerId, 36); field(handshake.modelNumber, 16)
        check(buffer.position() == HANDSHAKE_SIZE)
        return buffer.array()
    }

    /** Unsigned 16-bit nonzero sequence supplied by caller; positive session ID is opaque. */
    fun encodeHeartRateMeasurement(sequence: Int, sessionId: Long): ByteArray = encodeHeartRate(7, sequence, sessionId)

    /** Static stop encoding only, not an independently validated cancellation lifecycle. */
    fun encodeHeartRateStop(sequence: Int, sessionId: Long): ByteArray = encodeHeartRate(10, sequence, sessionId)

    private fun encodeHeartRate(message: Int, sequence: Int, sessionId: Long): ByteArray {
        require(sequence in 1..65535) { "Sequence must be a nonzero UInt16" }
        require(sessionId > 0) { "Session ID must be a positive Long" }
        return ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
            .put(0x0a).put(0x0a).put(0x04).put(0xe0.toByte()).putShort(sequence.toShort())
            .put(0x1a).put(0x80.toByte()).put(message.toByte()).put(0x9b.toByte()).put(0)
            .put(0xa0.toByte()).putLong(sessionId).array()
    }

    private fun textField(value: String, width: Int): AlphaFixedField {
        require(value.all { it.code in 0x20..0x7e }) { "Only printable ASCII configuration fields are supported" }
        require(value.length <= width) { "Configuration field exceeds $width bytes" }
        return AlphaFixedField(value.toByteArray(StandardCharsets.US_ASCII).copyOf(width))
    }
}
