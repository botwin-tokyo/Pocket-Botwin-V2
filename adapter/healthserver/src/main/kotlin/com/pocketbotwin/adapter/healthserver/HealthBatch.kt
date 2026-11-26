package com.pocketbotwin.adapter.healthserver

import kotlinx.serialization.json.*

/** RFC 8785 subset used by this exporter: decimal measurements are strings, JSON numbers are safe integers. */
object HealthCanonical {
    fun encode(value:JsonElement):String=when(value) {
        is JsonObject -> value.keys.sorted().joinToString(",","{","}"){encode(JsonPrimitive(it))+":"+encode(value.getValue(it))}
        is JsonArray -> value.joinToString(",","[","]"){encode(it)}
        is JsonPrimitive -> if(value.isString) {
            val s=value.content
            var i=0
            while(i<s.length) {
                val c=s[i]
                if(c.isHighSurrogate()){require(i+1<s.length && s[i+1].isLowSurrogate());i++}
                else require(!c.isLowSurrogate())
                i++
            }
            value.toString()
        } else when(value.content) {
            "null","true","false" -> value.content
            else -> value.content.toLong().also {require(it in -9007199254740991L..9007199254740991L)}.toString()
        }
    }
    fun item(id:String,revision:Long,payload:JsonObject,deleted:Boolean=false,kind:String="scalar_observation")=buildJsonObject {
        require(id.length in 1..200 && id.none {it.code<32} && revision in 1..9007199254740991L)
        put("source_record_id",id);put("source_revision",revision);put("kind",kind)
        put("operation",if(deleted)"tombstone" else "upsert");put("payload",if(deleted)JsonObject(emptyMap()) else payload)
    }
    fun batch(id:String,namespace:String,generated:String,items:List<JsonObject>):ByteArray {
        require(items.size in 1..1000)
        return encode(buildJsonObject {
            put("schema_version","pb-health-export-1");put("canonicalization","jcs-rfc8785-v1")
            put("batch_id",HealthServerClient.uuid(id));put("source_namespace",namespace);put("generated_at",generated);put("items",JsonArray(items))
        }).toByteArray().also {require(it.size<=5*1024*1024)}
    }
}
