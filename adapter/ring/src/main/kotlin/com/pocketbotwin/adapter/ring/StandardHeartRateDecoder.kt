package com.pocketbotwin.adapter.ring

data class StandardHeartRate(
    val bpm: Int?, val contact: Boolean?, val energyKj: Int?, val rrTicks: List<Int>,
    val conformant: Boolean, val issue: String?, val trailingHex: String = "",
)

/** Bluetooth HRS flags determine field presence; unannounced bytes are never guessed. */
object StandardHeartRateDecoder {
    fun decode(bytes: ByteArray): StandardHeartRate {
        var index=0
        fun take():Int { require(index<bytes.size) {"Truncated standard heart-rate packet"}; return bytes[index++].toInt() and 255 }
        fun u16():Int {val low=take();return low or (take() shl 8)}
        return try {
            val flags=take()
            val bpm=if(flags and 1!=0) u16() else take()
            val supported=flags and 4!=0
            val contact=if(supported) flags and 2!=0 else null
            val energy=if(flags and 8!=0)u16() else null
            val rr=mutableListOf<Int>()
            if(flags and 16!=0) {
                require(index<bytes.size && (bytes.size-index)%2==0) {"Missing or truncated RR intervals"}
                while(index<bytes.size)rr+=u16()
            }
            val trailing=bytes.drop(index).joinToString("") {"%02x".format(it.toInt() and 255)}
            val issue=when {flags and 224!=0 -> "Reserved flags set"; !supported && flags and 2!=0 -> "Contact flag without support"; trailing.isNotEmpty() -> "Unannounced trailing bytes"; bpm==0 -> "Zero BPM is not a saved reading"; else -> null}
            StandardHeartRate(bpm,contact,energy,rr,issue==null,issue,trailing)
        } catch(e:IllegalArgumentException) {StandardHeartRate(null,null,null,emptyList(),false,e.message)}
    }
}

/** Bounded retries within a user-started session. Successful subscriptions must stabilize. */
class RingRetryBudget {
    private var attempt=0
    fun nextDelayMillis(): Long? {
        val delays=listOf(2000L,5000L,15000L,30000L,60000L)
        return if(attempt<delays.size)delays[attempt++] else null
    }
    fun stable() {attempt=0}
}
