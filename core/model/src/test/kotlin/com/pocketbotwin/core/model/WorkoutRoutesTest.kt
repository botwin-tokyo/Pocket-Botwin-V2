package com.pocketbotwin.core.model
import org.junit.Test
import org.junit.Assert.*
class WorkoutRoutesTest {
    private fun point(elapsed:Long,lat:Double)=WorkoutRoutePoint(1000+elapsed,elapsed,lat,0.0,3f)
    @Test fun routeRejectsPausesStaleJumpsAndStationaryNoise() {
        val a=point(0,0.0);val b=point(5000,0.0001);val c=point(10000,0.0002)
        assertTrue(validWorkoutPoint(b,6000));assertFalse(validWorkoutPoint(b,50000))
        val all=summarizeWorkoutRoute(listOf(a,b,c),emptyList(),"walking")
        assertEquals(22.24,all.meters,0.2)
        val paused=summarizeWorkoutRoute(listOf(a,b,c),listOf(WorkoutInterval(WorkoutIntervalKind.PAUSE,0,6000,0,9000)),"walking")
        assertEquals(11.12,paused.meters,0.2)
        assertEquals(0.0,summarizeWorkoutRoute(listOf(a,point(5000,1.0)),emptyList(),"running").meters,0.0)
        assertEquals(0.0,summarizeWorkoutRoute(listOf(a,point(5000,0.000001)),emptyList(),"walking").meters,0.0)
    }
}
