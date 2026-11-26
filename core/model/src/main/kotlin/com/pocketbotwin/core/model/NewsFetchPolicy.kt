package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneId

@Serializable data class NewsFetchState(
    val day:String="", val attempts:Int=0, val completedDay:String="", val bootstrapDay:String="",
    val lastAttempt:Long=0, val nextAt:Long=0, val leaseUntil:Long=0, val requests:Int=0,
    val etag:String?=null, val modified:String?=null, val bodyDate:String?=null,
)
object NewsFetchPolicy {
    const val MINUTE=60_000L
    fun reserve(s:NewsFetchState, now:Long, zone:ZoneId, hasCache:Boolean, explicit:Boolean=false):NewsFetchState? {
        val local=Instant.ofEpochMilli(now).atZone(zone);val day=local.toLocalDate().toString()
        if(day<s.day || now<s.leaseUntil || now<s.nextAt || (s.lastAttempt>0 && now<s.lastAttempt+15*MINUTE))return null
        val attempts=if(s.day==day)s.attempts else 0
        if(!explicit) {
            if(attempts>=3 || s.completedDay==day)return null
            if(local.hour<9 && (hasCache || s.bootstrapDay==day))return null
        }
        return s.copy(day=day,attempts=attempts+1,lastAttempt=now,leaseUntil=now+2*MINUTE,
            nextAt=now+(if(attempts==0)15 else 60)*MINUTE,requests=s.requests+1,
            bootstrapDay=if(local.hour<9)day else s.bootstrapDay)
    }
    fun complete(s:NewsFetchState, now:Long,zone:ZoneId,bodyDate:String):NewsFetchState {
        val local=Instant.ofEpochMilli(now).atZone(zone)
        val current=bodyDate==local.toLocalDate().toString() && local.hour>=9
        return s.copy(completedDay=if(current)s.day else s.completedDay,leaseUntil=0,
            nextAt=if(current)s.lastAttempt+15*MINUTE else s.nextAt,bodyDate=bodyDate)
    }
}
