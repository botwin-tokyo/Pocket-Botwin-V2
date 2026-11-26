package com.pocketbotwin.core.model
import org.junit.Test
import org.junit.Assert.*
class WorkoutCaloriesTest {
    private val input=WorkoutEstimate("met",weightKg=80.0,weightMeasuredAt=1,met=4.5,activeMillis=1800000,calculatedAt=2)
    @Test fun grossAndNetAreSeparateAndInputsPreserved() {
        val estimate=estimateWorkoutCalories("fixture",input)
        assertEquals(189.0,estimate.grossKcal!!,0.0001);assertEquals(147.0,estimate.activeKcal!!,0.0001)
        assertEquals(80.0,estimate.weightKg!!,0.0)
    }
    @Test fun missingInvalidAndWrongActivityNeverProduceCalories() {
        assertNull(estimateWorkoutCalories("strength",input.copy(weightKg=null)).grossKcal)
        assertNull(estimateWorkoutCalories("strength",input.copy(weightKg=Double.NaN)).grossKcal)
        assertNull(estimateWorkoutCalories("cycling",input.copy(method="running-argus",distanceMeters=1000.0)).grossKcal)
        assertNull(estimateWorkoutCalories("strength",input.copy(activeMillis=0)).grossKcal)
    }
    @Test fun runningAndConsoleMethodsStayDistinct() {
        val running=estimateWorkoutCalories("running",input.copy(method="running-argus",distanceMeters=5000.0))
        assertEquals((0.95*80+0.84)*5*1.07,running.grossKcal!!,0.00001)
        val console=estimateWorkoutCalories("assault_bike",input.copy(method="console",weightKg=null,consoleKcal=123.0))
        assertEquals(123.0,console.consoleKcal!!,0.0);assertNull(console.grossKcal)
    }
}
