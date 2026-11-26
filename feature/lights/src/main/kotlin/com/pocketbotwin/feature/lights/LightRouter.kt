package com.pocketbotwin.feature.lights

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*

internal data class LightDispatch(val route:LightRoute,val transport:LightTransport)

/** Resolve once before dispatch. This class never retries a write on another transport. */
internal class LightRouter(private val cloud:LightsAccess,private val local:LocalLightsAccess,private val online:()->Boolean,private val now:()->Long) {
    fun select(account:String,device:LightDevice,disk:LightsDisk,setting:LightSetting?=null):LightDispatch {
        val preferred=disk.local[device.key]?.route?:LightRoute.CLOUD
        fun binding(route:LightRoute)=disk.bindings.firstOrNull {it.deviceKey==device.key&&it.route==route}
        fun supports(b:LightBinding)=setting==null||b.capabilities.any {c->c.type==setting.type&&c.instance==setting.instance&&runCatching {LightValues.validate(c,setting.value)}.isSuccess}
        fun localRoute(route:LightRoute,readyOnly:Boolean):LightDispatch? {
            val b=binding(route)?:return null
            val status=local.availability(b)
            if(!supports(b)||!status.canConnect||readyOnly&&!status.ready)return null
            return LightDispatch(route,local.transport(b))
        }
        if(preferred==LightRoute.AUTO) {
            localRoute(LightRoute.LAN,true)?.let {return it}
            localRoute(LightRoute.BLUETOOTH,true)?.let {return it}
            // When cloud cannot be used, an explicit user action may try a verified nearby link.
            // Healthy cellular/cloud never waits for a speculative Bluetooth connection.
            if(!cloud.cloudConnected()||disk.authBlocked||now()<disk.retryAt||!online())localRoute(LightRoute.BLUETOOTH,false)?.let {return it}
        } else if(preferred!=LightRoute.CLOUD) {
            return localRoute(preferred,false)?:throw IllegalArgumentException(binding(preferred)?.let {if(!supports(it))"This setting is not supported by the selected local connection" else local.availability(it).reason}?:"Link this light locally before choosing that connection")
        }
        require(cloud.cloudConnected()){ "Cloud is disconnected. Choose a linked nearby connection or reconnect your API key." }
        require(!disk.authBlocked){"Govee key needs attention; nearby control can still be used"}
        require(now()>=disk.retryAt){"Waiting for Govee's cloud cooldown"}
        require(online()){ "Cloud needs internet. Use a linked nearby connection when available." }
        return LightDispatch(LightRoute.CLOUD,cloud.transport(account))
    }
}
