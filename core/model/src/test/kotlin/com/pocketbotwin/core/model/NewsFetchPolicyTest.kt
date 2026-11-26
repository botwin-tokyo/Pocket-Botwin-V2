package com.pocketbotwin.core.model
import org.junit.Test
import org.junit.Assert.*
import java.time.*
class NewsFetchPolicyTest {
    private val zone=ZoneId.of("America/Toronto")
    private fun time(value:String)=LocalDateTime.parse(value).atZone(zone).toInstant().toEpochMilli()
    @Test fun `cache does not request before nine and completed day stays local`() {
        assertNull(NewsFetchPolicy.reserve(NewsFetchState(),time("2026-10-23T08:59:00"),zone,true))
        val s=NewsFetchPolicy.reserve(NewsFetchState(),time("2026-10-23T09:00:00"),zone,true)!!
        val done=NewsFetchPolicy.complete(s,time("2026-10-23T09:00:10"),zone,"2026-10-23")
        assertNull(NewsFetchPolicy.reserve(done,time("2026-10-23T16:00:00"),zone,true))
        assertNotNull(NewsFetchPolicy.reserve(done,time("2026-10-24T09:00:00"),zone,true))
    }
    @Test fun `bootstrap does not satisfy post nine and stale attempts are bounded`() {
        val b=NewsFetchPolicy.reserve(NewsFetchState(),time("2026-10-23T08:00:00"),zone,false)!!
        val s=NewsFetchPolicy.complete(b,time("2026-10-23T08:00:10"),zone,"2026-10-23")
        val second=NewsFetchPolicy.reserve(s,time("2026-10-23T09:00:00"),zone,true)!!
        assertNull(NewsFetchPolicy.reserve(second,time("2026-10-23T09:59:00"),zone,true))
        val third=NewsFetchPolicy.reserve(second,time("2026-10-23T10:00:00"),zone,true)!!
        assertNull(NewsFetchPolicy.reserve(third,time("2026-10-23T12:00:00"),zone,true))
        assertNotNull(NewsFetchPolicy.reserve(third,time("2026-10-23T12:00:00"),zone,true,true))
    }
    @Test fun `rollback and same day timezone changes cannot bypass completed slot`() {
        val s=NewsFetchState(day="2026-10-23",completedDay="2026-10-23",lastAttempt=time("2026-10-23T09:00:00"))
        assertNull(NewsFetchPolicy.reserve(s,time("2026-10-22T12:00:00"),zone,true,true))
        assertNull(NewsFetchPolicy.reserve(s,time("2026-10-23T12:00:00"),ZoneId.of("UTC"),true))
    }
    @Test fun `DST mornings have one local nine oclock slot`() {
        for(day in listOf("2026-03-08","2026-11-01")) {
            assertNull(NewsFetchPolicy.reserve(NewsFetchState(),time("${day}T08:59:59"),zone,true))
            val s=NewsFetchPolicy.reserve(NewsFetchState(),time("${day}T09:00:00"),zone,true)!!
            val done=NewsFetchPolicy.complete(s,time("${day}T09:00:01"),zone,day)
            assertNull(NewsFetchPolicy.reserve(done,time("${day}T23:00:00"),zone,true))
        }
    }
    @Test fun `persisted lease and server backoff block normal and explicit callers`() {
        val t=time("2026-10-23T09:00:00")
        val s=NewsFetchPolicy.reserve(NewsFetchState(),t,zone,false)!!
        assertNull(NewsFetchPolicy.reserve(s,t+1000,zone,false,true))
        assertNull(NewsFetchPolicy.reserve(s.copy(nextAt=t+86_400_000),t+3600_000,zone,false,true))
    }
}
