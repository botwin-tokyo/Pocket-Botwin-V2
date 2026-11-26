package com.pocketbotwin.core.model

import org.junit.Assert.*
import org.junit.Test

class FitIndexPresentationTest {
    @Test fun poundsMatchesShippedDisplayRuleWithoutChangingCanonicalMass() {
        // Synthetic inputs, not personal captured readings.
        listOf(0.0 to 0.0, 0.001 to 0.1, 3.0 to 6.6, 60.0 to 132.2, 70.0 to 154.4,
            80.0 to 176.4).forEach { (kg, expected) ->
            assertEquals(expected,FitIndexPresentation.poundsAtPointTwo(kg),1e-9)
        }
    }
    @Test fun ageAdjustmentRequiresExplicitFlagAndPreservesNativeValue() {
        val native = FitIndexPresentation.metabolicAge(35,false)
        val adjusted = FitIndexPresentation.metabolicAge(35,true)
        assertEquals(35,native.value);assertEquals(33,adjusted.value)
        assertEquals(35,adjusted.nativeValue)
        assertNotEquals(native.algorithm,adjusted.algorithm)
        assertTrue(native.qualification.contains("not been imported"))
    }
    @Test fun unavailableAgeDoesNotBecomeNegative() {
        assertEquals(0,FitIndexPresentation.metabolicAge(0,true).value)
        assertEquals(1,FitIndexPresentation.metabolicAge(1,true).value)
    }
    @Test(expected=IllegalArgumentException::class) fun invalidMassRejected() {
        FitIndexPresentation.poundsAtPointTwo(Double.NaN)
    }
}
