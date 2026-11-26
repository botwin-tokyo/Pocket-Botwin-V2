package com.pocketbotwin.feature.lights

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class LightRouterTest {
    private val capability=LightCapability("devices.capabilities.range","brightness",Json.parseToJsonElement("""{"dataType":"INTEGER","range":{"min":1,"max":100}}""").jsonObject)
    private val device=LightDevice("test","H6008",capabilities=listOf(capability))
    private val binding=LightBinding(device.key,LightRoute.BLUETOOTH,"synthetic","profile",1,listOf(capability))
    private val transport=object:LightTransport {
        override suspend fun discover()=listOf(device)
        override suspend fun read(device:LightDevice)=LightObservation()
        override suspend fun write(device:LightDevice,setting:LightSetting)=Unit
        override suspend fun scenes(device:LightDevice,diy:Boolean)=emptyList<LightCapability>()
    }
    private val cloud=object:LightsAccess {
        override fun account()="scope"
        override suspend fun connect(key:String)="scope" to listOf(device)
        override suspend fun disconnect()=Unit
        override fun transport(account:String)=transport
    }
    private fun local(ready:Boolean,canConnect:Boolean=true)=object:LocalLightsAccess {
        override fun availability(binding:LightBinding)=LightLinkState(canConnect,ready,"Permission needed")
        override suspend fun scan(devices:List<LightDevice>)=emptyList<NearbyLight>()
        override suspend fun link(device:LightDevice,candidate:NearbyLight)=binding
        override fun transport(binding:LightBinding)=transport
        override fun close()=Unit
    }
    private fun disk(route:LightRoute)=LightsDisk(devices=listOf(device),local=mapOf(device.key to LightLocal(selected=true,route=route)),bindings=listOf(binding))
    @Test fun autoUsesReadyLocalDespiteCloudAuthAndNetworkFailure() {
        val route=LightRouter(cloud,local(true),{false},{100}).select("scope",device,disk(LightRoute.AUTO).copy(authBlocked=true,retryAt=500))
        assertEquals(LightRoute.BLUETOOTH,route.route)
    }
    @Test fun autoAwayUsesCloudWithoutTryingToConnectBluetooth() {
        assertEquals(LightRoute.CLOUD,LightRouter(cloud,local(false),{true},{100}).select("scope",device,disk(LightRoute.AUTO)).route)
    }
    @Test fun autoWithoutInternetCanReconnectVerifiedNearbyLink() {
        assertEquals(LightRoute.BLUETOOTH,LightRouter(cloud,local(false),{false},{100}).select("scope",device,disk(LightRoute.AUTO)).route)
    }
    @Test fun explicitLocalDoesNotSilentlyRouteUnsupportedSceneToCloud() {
        assertThrows(IllegalArgumentException::class.java){LightRouter(cloud,local(true),{true},{100}).select("scope",device,disk(LightRoute.BLUETOOTH),LightSetting("devices.capabilities.dynamic_scene","lightScene",JsonPrimitive(1)))}
    }
    @Test fun permissionDeniedCanFallBackOnlyDuringAutoSelection() {
        assertEquals(LightRoute.CLOUD,LightRouter(cloud,local(false,false),{true},{100}).select("scope",device,disk(LightRoute.AUTO)).route)
        assertThrows(IllegalArgumentException::class.java){LightRouter(cloud,local(false,false),{true},{100}).select("scope",device,disk(LightRoute.BLUETOOTH))}
    }
}
