package com.pocketbotwin.feature.health

import androidx.room.withTransaction
import com.pocketbotwin.core.contracts.*
import kotlinx.serialization.json.*

/** Read through the owning Room instance. Pages share one SQLite snapshot. */
class HealthServerExport(private val db:HealthDatabase):HealthExportSource {
    override suspend fun snapshot(consume:suspend (HealthExportRecord)->Unit) = db.withTransaction {
        val sql=db.openHelper.readableDatabase
        val queries=listOf(
            Triple("sleep","SELECT s.identity,s.payload,0,s.raw,s.receivedAt,s.acquisition FROM sleep_records s WHERE NOT EXISTS (SELECT 1 FROM sleep_records newer WHERE newer.identity=s.identity AND (newer.receivedAt>s.receivedAt OR (newer.receivedAt=s.receivedAt AND newer.id>s.id))) ORDER BY s.identity,s.id",""),
            Triple("sleep","SELECT identity,'{}',1 FROM sleep_deleted ORDER BY identity",""),
            Triple("workout","SELECT w.id,w.payload,0,d.payload FROM workouts w LEFT JOIN workout_details d ON w.id=d.id ORDER BY w.id",""),
            Triple("heart","SELECT id,payload,deleted FROM health_events ORDER BY id",""),
            Triple("metric","SELECT identity,payload,0,receivedAt FROM health_metrics ORDER BY identity",""),
            Triple("metric","SELECT identity,'{}',1 FROM health_metric_deleted ORDER BY identity","")
        )
        for((source,query) in queries) {
            var offset=0
            while(true) {
                val rows=sql.query("$query LIMIT 200 OFFSET $offset").use {c->buildList {
                    while(c.moveToNext()) {
                        var payload=c.getString(1)
                        if(source=="sleep" && c.columnCount==6) {
                            payload=JsonObject(Json.parseToJsonElement(payload).jsonObject+buildJsonObject {
                                if(!c.isNull(3))put("rawHex",c.getString(3))
                                put("receivedAt",c.getLong(4));put("acquisition",c.getString(5))
                            }).toString()
                        }
                        if(source=="workout" && !c.isNull(3))payload=JsonObject(Json.parseToJsonElement(payload).jsonObject+mapOf("details" to Json.parseToJsonElement(c.getString(3)))).toString()
                        if(source=="metric" && c.columnCount==4) {
                            val obj=Json.parseToJsonElement(payload).jsonObject
                            if(obj.getValue("end").jsonPrimitive.long>c.getLong(3)+300000)
                                payload=JsonObject(obj+mapOf("qualified" to JsonPrimitive(false),"qualification" to JsonPrimitive("Device timestamp is in the future; original retained locally"))).toString()
                        }
                        add(HealthExportRecord(source,c.getString(0),payload,c.getInt(2)!=0))
                    }
                }}
                if(rows.isEmpty())break
                for(row in rows)consume(row)
                offset+=rows.size
            }
        }
    }
}
