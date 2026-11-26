package com.pocketbotwin.core.contracts

import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.StateFlow

interface LightTransport {
    suspend fun prepare(device:LightDevice) {}
    suspend fun discover():List<LightDevice>
    suspend fun read(device:LightDevice):LightObservation
    suspend fun write(device:LightDevice,setting:LightSetting)
    suspend fun scenes(device:LightDevice,diy:Boolean=false):List<LightCapability>
}
interface LightsAccess {
    fun account():String?
    fun cloudConnected():Boolean=account()!=null
    suspend fun connect(key:String):Pair<String,List<LightDevice>>
    suspend fun disconnect()
    fun transport(account:String):LightTransport
}
interface LocalLightsAccess {
    fun availability(binding:LightBinding):LightLinkState
    suspend fun scan(devices:List<LightDevice>):List<NearbyLight>
    suspend fun link(device:LightDevice,candidate:NearbyLight):LightBinding
    fun transport(binding:LightBinding):LightTransport
    fun close()
}
object NoLocalLights:LocalLightsAccess {
    override fun availability(binding:LightBinding)=LightLinkState()
    override suspend fun scan(devices:List<LightDevice>)=emptyList<NearbyLight>()
    override suspend fun link(device:LightDevice,candidate:NearbyLight):LightBinding=error("Local control is not available")
    override fun transport(binding:LightBinding):LightTransport=error("Local control is not available")
    override fun close()=Unit
}
interface LightsRepository {
    val state:StateFlow<LightsState>
    suspend fun configure(key:String)
    suspend fun disconnect()
    suspend fun discover(manual:Boolean=false)
    suspend fun refresh(keys:List<String>,manual:Boolean=false)
    suspend fun local(key:String,value:LightLocal)
    suspend fun command(keys:List<String>,settings:List<LightSetting>)
    fun leave()
    suspend fun group(value:LightGroup?,deleteId:String?=null)
    suspend fun preset(value:LightPreset?,deleteId:String?=null)
    suspend fun scenes(key:String,manual:Boolean=false)
    suspend fun sceneFavorite(key:String,value:String,favorite:Boolean)
    suspend fun scanNearby() {}
    suspend fun linkNearby(key:String,candidateId:String) {}
    suspend fun forgetLocal(key:String) {}
}
