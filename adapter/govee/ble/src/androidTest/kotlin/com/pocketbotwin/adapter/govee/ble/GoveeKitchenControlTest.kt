package com.pocketbotwin.adapter.govee.ble

import android.Manifest
import android.content.pm.PackageManager
import androidx.test.platform.app.InstrumentationRegistry
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Manual opt-in hardware acceptance; never runs control without an explicit invocation flag. */
class GoveeKitchenControlTest {
    @Test fun independentControlsRestoreStartingState()=runBlocking {
        val args=InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("allowKitchenControl")=="true"&&args.getString("device")!=null)
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        assertNotEquals("Hardware test must have no Internet permission",PackageManager.PERMISSION_GRANTED,context.checkSelfPermission(Manifest.permission.INTERNET))
        val device=LightDevice(args.getString("device")!!,"H6008","Kitchen 1",capabilities=H6008Codec.capabilities)
        val local=GoveeNearbyAccess(context);val log=mutableListOf<JsonElement>()
        try {
            val candidates=local.scan(listOf(device));assertEquals(1,candidates.size)
            val binding=local.link(device,candidates.single());val transport=local.transport(binding)
            val baseline=transport.read(device)
            fun setting(instance:String,value:Int)=LightSetting(H6008Codec.capabilities.first {it.instance==instance}.type,instance,JsonPrimitive(value))
            suspend fun apply(instance:String,value:Int) {
                transport.prepare(device);transport.write(device,setting(instance,value));delay(300)
                val observed=transport.read(device)
                log+=buildJsonObject {put("instance",instance);put("desired",value);put("reported",observed.number(instance));put("source",observed.source.name)}
                assertEquals(instance,value,observed.number(instance))
            }
            val power=baseline.number("powerSwitch")!!;val brightness=baseline.number("brightness")!!
            val kelvin=baseline.number("colorTemperatureK");val rgb=baseline.number("colorRgb")
            val canRestoreMode=kelvin==0&&rgb!=null||kelvin!=null&&kelvin in 2700..6500&&kelvin%100==0
            var restored:LightObservation?=null
            try {
                apply("brightness",if(brightness<100)brightness+1 else brightness-1)
                apply("powerSwitch",0);apply("powerSwitch",1)
                if(canRestoreMode){apply("colorRgb",255);apply("colorTemperatureK",6000)}
            }finally {
                withContext(NonCancellable) {
                    val failures=mutableListOf<Throwable>()
                    val restore=listOfNotNull(setting("brightness",brightness),if(canRestoreMode)if(kelvin!!>0)setting("colorTemperatureK",kelvin) else setting("colorRgb",rgb!!) else null,setting("powerSwitch",power))
                    restore.forEach {s->runCatching {transport.write(device,s);delay(200)}.onFailure {failures+=it}}
                    restored=transport.read(device)
                    context.filesDir.resolve("govee-control-acceptance.json").writeText(buildJsonObject {
                        put("internetPermission",false);put("identityVerified",true);put("baseline",JsonObject(baseline.values));put("operations",JsonArray(log));put("restored",JsonObject(restored!!.values));put("restorationErrors",failures.size)
                    }.toString())
                    assertTrue("Restoration command failure",failures.isEmpty())
                    assertEquals(power,restored!!.number("powerSwitch"));assertEquals(brightness,restored!!.number("brightness"))
                    if(canRestoreMode)assertEquals(if(kelvin!!>0)kelvin else rgb,restored!!.number(if(kelvin>0)"colorTemperatureK" else "colorRgb"))
                }
            }
        }finally {local.close()}
    }
}
