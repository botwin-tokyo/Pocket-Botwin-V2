package com.pocketbotwin.adapter.scale

/** Startup fields recovered from the observed FFF0 scale connection. No history deletion. */
object QnScaleSetup {
    const val SERVICE = "0000fff0-0000-1000-8000-00805f9b34fb"
    const val NOTIFY = "0000fff1-0000-1000-8000-00805f9b34fb"
    const val WRITE = "0000fff2-0000-1000-8000-00805f9b34fb"
    const val ADVERTISED_SERVICE = "0000ffe0-0000-1000-8000-00805f9b34fb"

    enum class TimeOrigin(val seconds: Long) { LEGACY_EAST_EIGHT(946656000L), UTC_2000(946684800L) }
    enum class Unit(val wire: Int) { KILOGRAM(1), POUND(2) }
    /** Wire sex value, not an inferred mapping from gender labels. */
    enum class ProfileSex(val wire: Int) { SDK_SEX_1(0), SDK_OTHER_SEX(1) }

    fun profile(deviceId: Int, unit: Unit, heightCm: Int, ageYears: Int, sex: ProfileSex): ByteArray {
        require(heightCm in 50..250 && ageYears in 1..120)
        return ScaleFrameCodec.encode(0x13, deviceId, unit.wire, 0x10, heightCm, ageYears, sex.wire)
    }

    fun time(deviceId: Int, currentMillis: Long, origin: TimeOrigin): ByteArray {
        require(currentMillis >= 0)
        val elapsed = currentMillis / 1000 - origin.seconds
        require(elapsed in 0..0xffff_ffffL)
        return ScaleFrameCodec.encode(0x20, deviceId, *((0..3).map { ((elapsed ushr (it * 8)) and 255).toInt() }.toIntArray()))
    }

    /** Strict exception for the observed firmware's 0x21 control ACK length anomaly. */
    fun isTimeAcknowledgment(frame: ByteArray, deviceId: Int): Boolean {
        if (deviceId !in 0..255 || frame.size != 5) return false
        val b = frame.map { it.toInt() and 255 }
        return b[0] == 0x21 && b[1] in 4..5 && b[2] == deviceId && b[3] == 1 &&
            b.take(4).sum() and 255 == b[4]
    }

    fun qualifiesHello(frame: ByteArray, address: String): Boolean {
        if (ScaleFrameCodec.validationError(frame) != null || frame.size != 17) return false
        if (!address.matches(Regex("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}"))) return false
        val b = frame.map { it.toInt() and 255 }
        val mac = address.split(':').map { it.toInt(16) }.reversed()
        return b[0] == 0x12 && b[2] == 0xff && b.subList(3, 9) == mac &&
            b.subList(9, 13) == listOf(3, 3, 5, 0) && b.subList(14, 16) == listOf(5, 7)
        // Byte13 is the changing state/counter also seen in advertisement byte4, not firmware identity.
    }

    fun isProfileAcknowledgment(frame: ByteArray, deviceId: Int): Boolean {
        if (ScaleFrameCodec.validationError(frame) != null || frame.size != 11) return false
        val b = frame.map { it.toInt() and 255 }
        // Protocol opcode14 carries response metadata (including hardware version at6/7), not a fixed success payload.
        return b[0] == 0x14 && b[2] == deviceId
    }

    /** Fingerprint only: caller must separately match the user's selected scale address. */
    fun matchesObservedManufacturerData(companyId: Int, manufacturerData: ByteArray): Boolean =
        companyId == 0xffff && manufacturerData.size == 11 &&
            manufacturerData.take(4).map { it.toInt() and 255 } == listOf(0x08, 0xa1, 0, 0)

    /** Byte4 changes with device state; the advertised address remains identity, not that status. */
    fun matchesAdvertisement(companyId:Int,data:ByteArray,address:String):Boolean {
        if(!matchesObservedManufacturerData(companyId,data))return false
        if(!address.matches(Regex("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}")))return false
        return data.takeLast(6).map {it.toInt() and 255} == address.split(':').map {it.toInt(16)}.reversed()
    }
}
