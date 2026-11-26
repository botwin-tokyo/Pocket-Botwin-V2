package com.pocketbotwin.adapter.govee

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.serialization.json.*
import java.util.UUID
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

class GoveeClient(private val credential:suspend ()->SecretMaterial,private val http:HttpTransport=SafeHttpTransport(),private val now:()->Long=System::currentTimeMillis):LightTransport {
    private val json=Json {ignoreUnknownKeys=true}
    private suspend fun request(path:String,payload:JsonObject?=null):JsonObject {
        val response=credential().use {secret->
            http.execute(HttpRequest("$ORIGIN/router/api/v1/$path",method=if(payload==null)"GET" else "POST",
                headers=mapOf("Govee-API-Key" to secret.bytes.toString(Charsets.UTF_8),"Accept" to "application/json","Content-Type" to "application/json"),
                body=payload?.let {buildJsonObject {put("requestId",UUID.randomUUID().toString());put("payload",it)}.toString().toByteArray()},timeoutMillis=15000,maxResponseBytes=8*1024*1024))
        }
        val retry=response.headers.entries.firstOrNull {it.key.equals("Retry-After",true)}?.value?.firstOrNull()
        val retryAt=retry?.toLongOrNull()?.coerceIn(0,604800)?.let {now()+it*1000}?:runCatching {ZonedDateTime.parse(retry,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()}.getOrDefault(0)
        if(response.status !in 200..299)throw LightApiFailure(response.status,retryAt)
        val root=json.parseToJsonElement(response.text()).jsonObject
        val code=root["code"]?.jsonPrimitive?.intOrNull?:throw IllegalArgumentException("Missing Govee response status")
        if(code!=200)throw LightApiFailure(code,retryAt)
        return root
    }
    override suspend fun discover():List<LightDevice> {
        val list=json.decodeFromJsonElement<List<LightDevice>>(request("user/devices")["data"]?:error("Missing devices"))
        require(list.size<=2000 && list.map {it.key}.distinct().size==list.size){"Invalid device snapshot"}
        list.forEach {require(it.device.length in 1..256 && it.sku.length in 1..100 && it.deviceName.length<=500 && it.capabilities.size<=100);require(it.capabilities.map {c->c.key}.distinct().size==it.capabilities.size)}
        return list.filter {it.type=="devices.types.light"}
    }
    private fun identity(d:LightDevice)=buildJsonObject {put("sku",d.sku);put("device",d.device)}
    private fun payload(root:JsonObject,d:LightDevice):JsonObject {
        val p=root["payload"]?.jsonObject?:error("Missing payload")
        require(p["sku"]?.jsonPrimitive?.content==d.sku && p["device"]?.jsonPrimitive?.content==d.device){"Response device mismatch"};return p
    }
    override suspend fun read(device:LightDevice):LightObservation {
        val rows=payload(request("device/state",identity(device)),device)["capabilities"]?.jsonArray?:error("Missing state")
        require(rows.size<=100)
        val values=rows.associate {r->val c=r.jsonObject;"${c["type"]!!.jsonPrimitive.content}/${c["instance"]!!.jsonPrimitive.content}" to (c["state"]?.jsonObject?.get("value")?:JsonNull)}
        val online=(values["devices.capabilities.online/online"] as? JsonPrimitive)?.booleanOrNull
        return LightObservation(values,now(),online)
    }
    override suspend fun write(device:LightDevice,setting:LightSetting) {
        val c=device.capabilities.firstOrNull {it.type==setting.type && it.instance==setting.instance}?:error("Capability unavailable")
        LightValues.validate(c,setting.value)
        request("device/control",buildJsonObject {put("sku",device.sku);put("device",device.device);put("capability",buildJsonObject {put("type",setting.type);put("instance",setting.instance);put("value",setting.value)})})
    }
    override suspend fun scenes(device:LightDevice,diy:Boolean):List<LightCapability> {
        val p=payload(request(if(diy)"device/diy-scenes" else "device/scenes",identity(device)),device)
        val list=json.decodeFromJsonElement<List<LightCapability>>(p["capabilities"]?:error("Missing scene list"))
        require(list.size<=20 && list.all {it.options.size<=5000});return list
    }
    companion object {const val ORIGIN="https://openapi.api.govee.com";const val PROTOCOL="govee-router-v1"}
}
