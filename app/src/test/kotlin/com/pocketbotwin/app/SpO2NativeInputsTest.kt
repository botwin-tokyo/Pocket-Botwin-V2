package com.pocketbotwin.app

import org.junit.Assert.*
import org.junit.Test

class SpO2NativeInputsTest {
    @Test fun packedChannelsAreExpandedAsByteCarriersNotPercentages() {
        val input = SpO2NativeInputs.pack(listOf(SpO2ChannelSample(1000, 98, 95)))
        assertArrayEquals(longArrayOf(1000, 1000, 1000, 1000), input.times)
        assertArrayEquals(intArrayOf(98, 0, 0, 95), input.values)
        assertEquals(1, input.samples)
    }

    @Test fun preservesUnsignedByteAndNegativeFloatCarriers() {
        val input = SpO2NativeInputs.pack(listOf(SpO2ChannelSample(1000, 255, 255)))
        assertArrayEquals(intArrayOf(255, 0, 0, 255), input.values)
    }

    @Test fun rejectsMissingSamplesButPreservesOverlappingBlockOrder() {
        assertThrows(IllegalArgumentException::class.java) { SpO2NativeInputs.pack(emptyList()) }
        for (time in listOf(999L, 1000L)) {
            val result = SpO2NativeInputs.pack(listOf(SpO2ChannelSample(1000, 98, 95), SpO2ChannelSample(time, 98, 95)))
            assertEquals(time, result.times[4])
        }
    }

    @Test fun rejectsInvalidTimeAndOutOfRangeChannels() {
        for (sample in listOf(SpO2ChannelSample(0, 98, 95), SpO2ChannelSample(1000, -1, 95), SpO2ChannelSample(1000, 98, 256))) {
            assertThrows(IllegalArgumentException::class.java) { SpO2NativeInputs.pack(listOf(sample)) }
        }
    }
}
