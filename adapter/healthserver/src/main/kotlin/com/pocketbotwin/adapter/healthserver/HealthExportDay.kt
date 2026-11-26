package com.pocketbotwin.adapter.healthserver

import com.pocketbotwin.core.contracts.HealthExportRecord
import kotlinx.serialization.json.*
import java.time.*

/** Exactly one completed UTC calendar day; sleep belongs to its wake day. */
object HealthExportDay {
    val zone:ZoneId=ZoneId.of("UTC")
    fun previous(now:Long=System.currentTimeMillis()):String=Instant.ofEpochMilli(now).atZone(zone).toLocalDate().minusDays(1).toString()
    fun includes(row:HealthExportRecord,day:String):Boolean {
        LocalDate.parse(day)
        if(row.deleted)return false // Undated historical tombstones are not a day's measurements.
        val p=Json.parseToJsonElement(row.payload).jsonObject
        if(row.source=="phone_steps")return p["date"]?.jsonPrimitive?.content==day
        val time=when(row.source) {
            "sleep" -> p["end"]
            "workout" -> p["startedAt"]
            "body" -> p["observation"]?.jsonObject?.get("at")
            "breathing","body_circumference" -> p["at"]
            "heart" -> p["measurementAt"]?.takeUnless {it is JsonNull}?:p["receivedAt"]
            "blood_pressure" -> p["measuredAt"]?.takeUnless {it is JsonNull}?:p["receivedAt"]
            "metric" -> p["start"]
            else -> null // Profiles/goals are context, not additional days' measurements.
        }?.jsonPrimitive?.longOrNull?:return false
        return Instant.ofEpochMilli(time).atZone(zone).toLocalDate().toString()==day
    }
}
