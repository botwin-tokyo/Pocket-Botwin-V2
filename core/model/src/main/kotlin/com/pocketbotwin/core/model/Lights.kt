package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable data class LightCapability(val type:String,val instance:String,val parameters:JsonObject=JsonObject(emptyMap())) {
    val key:String get()="$type/$instance"
    val options:List<JsonObject> get()=(parameters["options"] as? JsonArray)?.mapNotNull {it as? JsonObject}.orEmpty()
    val range: IntRange? get()=(parameters["range"] as? JsonObject)?.let {r->val min=(r["min"] as? JsonPrimitive)?.intOrNull;val max=(r["max"] as? JsonPrimitive)?.intOrNull;if(min!=null && max!=null && min<=max)min..max else null}
}
@Serializable data class LightDevice(val device:String,val sku:String,val deviceName:String="",val type:String="devices.types.light",val capabilities:List<LightCapability> = emptyList()) {
    val key:String get()="$sku|$device"
    fun capability(instance:String)=capabilities.firstOrNull {it.instance==instance}
}
@Serializable enum class LightRoute { CLOUD, AUTO, BLUETOOTH, LAN }
@Serializable data class LightBinding(val deviceKey:String,val route:LightRoute,val address:String,val profile:String,val verifiedAt:Long,val capabilities:List<LightCapability> = emptyList())
data class NearbyLight(val id:String,val name:String,val route:LightRoute,val matchedDeviceKey:String?=null)
data class LightLinkState(val canConnect:Boolean=false,val ready:Boolean=false,val reason:String="Local control is not available")
@Serializable data class LightObservation(val values:Map<String,JsonElement> = emptyMap(),val observedAt:Long=0,val online:Boolean?=null,val source:LightRoute=LightRoute.CLOUD) {
    fun value(instance:String)=values.entries.firstOrNull {it.key.substringAfterLast('/')==instance}?.value?.takeUnless {it==JsonNull || it is JsonPrimitive && it.content.isBlank()}
    fun number(instance:String)=(value(instance) as? JsonPrimitive)?.intOrNull
}
@Serializable data class LightLocal(val selected:Boolean=false,val alias:String="",val room:String="",val favorite:Boolean=false,val order:Int=0,val missing:Boolean=false,val route:LightRoute=LightRoute.CLOUD)
@Serializable data class LightGroup(val id:String,val name:String,val members:List<String>)
@Serializable data class LightSetting(val type:String,val instance:String,val value:JsonElement)
@Serializable data class LightPreset(val id:String,val name:String,val targets:List<String>,val settings:List<LightSetting>,val order:Int=0)
@Serializable data class LightSceneCache(val capabilities:List<LightCapability> = emptyList(),val savedAt:Long=0,val favorites:Set<String> = emptySet())
@Serializable data class LightCommandOutcome(val id:String,val deviceKey:String,val instance:String,val desired:JsonElement,val status:String,val at:Long,val message:String="",val route:LightRoute=LightRoute.CLOUD)
@Serializable data class LightsDisk(val devices:List<LightDevice> = emptyList(),val local:Map<String,LightLocal> = emptyMap(),val observations:Map<String,LightObservation> = emptyMap(),
    val groups:List<LightGroup> = emptyList(),val presets:List<LightPreset> = emptyList(),val scenes:Map<String,LightSceneCache> = emptyMap(),
    val outcomes:List<LightCommandOutcome> = emptyList(),val discoveredAt:Long=0,val discoveryAttempt:Long=0,val retryAt:Long=0,val authBlocked:Boolean=false,
    val stateAttempts:Map<String,Long> = emptyMap(),val sceneAttempts:Map<String,Long> = emptyMap(),val bindings:List<LightBinding> = emptyList())
data class LightsState(val disk:LightsDisk=LightsDisk(),val configured:Boolean=false,val busy:Boolean=false,val message:String="Connect Govee to discover your lights",val broken:Boolean=false,val activeCommands:Set<String> = emptySet(),val nearby:List<NearbyLight> = emptyList(),val scanning:Boolean=false)
class LightApiFailure(val code:Int,val retryAt:Long=0):Exception("Govee request failed ($code)")
class LightCommandRejected(message:String):Exception(message)

/** Only known control families are executable; discovery alone never grants arbitrary commands. */
object LightValues {
    fun supported(c:LightCapability):Boolean=when(c.instance){
        "powerSwitch"->c.type=="devices.capabilities.on_off"
        "brightness"->c.type=="devices.capabilities.range"
        "colorRgb","colorTemperatureK"->c.type=="devices.capabilities.color_setting"
        "segmentedBrightness","segmentedColorRgb"->c.type=="devices.capabilities.segment_color_setting"
        "lightScene","diyScene","snapshot"->c.type in setOf("devices.capabilities.dynamic_scene","devices.capabilities.diy_color_setting","devices.capabilities.dynamic_setting","devices.capabilities.mode")
        else->false
    }
    fun validate(c:LightCapability,value:JsonElement) {
        require(supported(c)){"This control is not supported"}
        validateSchema(c.parameters,value,0)
    }
    private fun validateSchema(schema:JsonObject,value:JsonElement,depth:Int) {
        require(depth<6){"Capability schema is too deep"}
        val options=(schema["options"] as? JsonArray)?.mapNotNull {(it as? JsonObject)?.get("value")}
        val kind=(schema["dataType"] as? JsonPrimitive)?.content?.uppercase()
        when(kind) {
            "ENUM"->require(!options.isNullOrEmpty() && value in options){"Choose an available option"}
            "INTEGER"->{
                val v=(value as? JsonPrimitive)?.takeUnless {it.isString}?.longOrNull?:throw IllegalArgumentException("Integer required")
                val r=schema["range"] as? JsonObject?:throw IllegalArgumentException("Missing control range")
                val min=r["min"]?.jsonPrimitive?.longOrNull?:error("Missing minimum");val max=r["max"]?.jsonPrimitive?.longOrNull?:error("Missing maximum")
                val step=r["precision"]?.jsonPrimitive?.longOrNull?:1
                require(step>0 && v in min..max && (v-min)%step==0L){"Value is outside this light's supported range"}
            }
            "STRUCT"->{
                val obj=value as? JsonObject?:throw IllegalArgumentException("Structured value required")
                val fields=(schema["fields"] as? JsonArray)?.map {it.jsonObject}?:error("Missing fields")
                require(obj.keys.all {key->fields.any {it["fieldName"]?.jsonPrimitive?.content==key}}){"Unknown field"}
                fields.forEach {f->val name=f["fieldName"]?.jsonPrimitive?.content?:error("Missing field name");val v=obj[name]
                    require(v!=null || (f["required"] as? JsonPrimitive)?.booleanOrNull!=true){"Missing required field"}
                    if(v!=null)validateSchema(f,v,depth+1)
                }
            }
            "ARRAY"->{val a=value as? JsonArray?:throw IllegalArgumentException("Array required");require(a.isNotEmpty() && a.size<=256 && a.distinct().size==a.size && !options.isNullOrEmpty() && a.all {it in options}){"Invalid segment selection"}}
            else->throw IllegalArgumentException("This capability schema is not supported yet")
        }
    }
    fun setting(c:LightCapability,value:JsonElement)=LightSetting(c.type,c.instance,value).also {validate(c,value)}
}
