package com.pocketbotwin.adapter.govee.ble

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.Assume.assumeTrue

/** Explicitly invoked hardware investigation, never part of automatic unit validation. No writes. */
class GoveeReadOnlyProbeTest {
    @Test fun readVerifiedState()=runBlocking {
        val args=InstrumentationRegistry.getArguments();val address=args.getString("address");val expected=args.getString("device")
        assumeTrue(address!=null&&expected!=null)
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val row=Json.parseToJsonElement(context.filesDir.resolve("govee-scan.json").readText()).jsonArray.map {it.jsonObject}.first {it["address"]!!.jsonPrimitive.content==address}
        val fields=row["manufacturerData"]!!.jsonObject.map {it.key.toInt() to it.value.jsonPrimitive.content.chunked(2).map {it.toInt(16).toByte()}.toByteArray()}.toMap()
        require(H6008Codec.unencryptedAdvertisement(fields))
        val session=GoveeGattSession(context,address!!)
        try {
            session.open();session.info?.let {require(it.size>=2&&it[0].toInt() in 1..2&&it[1].toInt()==0){"Encrypted or unknown protocol"}}
            val identity=H6008Codec.identity(session.exchange(H6008Codec.readSerial()))
            require(identity==H6008Codec.canonicalIdentity(expected!!)){"Candidate identity mismatch"}
            val values=linkedMapOf<String,JsonElement>()
            for(frame in listOf(H6008Codec.readPower(),H6008Codec.readBrightness(),H6008Codec.readMode()))values.putAll(H6008Codec.decode(session.exchange(frame)))
            context.filesDir.resolve("govee-state.json").writeText(buildJsonObject {put("identityMatches",true);put("values",JsonObject(values))}.toString())
        }finally {session.close()}
    }
    @Test fun inspectCandidate()=runBlocking {
        val address=InstrumentationRegistry.getArguments().getString("address")
        assumeTrue(address!=null&&android.bluetooth.BluetoothAdapter.checkBluetoothAddress(address))
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val session=GoveeGattSession(context,address!!)
        try {
            session.open()
            context.filesDir.resolve("govee-gatt.json").writeText(buildJsonObject {
                put("properties",buildJsonObject {session.properties().forEach {(id,value)->put(id,value)}})
                put("info",session.info?.joinToString(""){"%02x".format(it.toInt() and 255)}?.let {JsonPrimitive(it)}?:JsonNull)
            }.toString())
        }finally {session.close()}
    }
    @Test fun boundedAdvertisementScan()=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val scanner=GoveeScanner(context);val found=scanner.scan()
        context.filesDir.resolve("govee-scan-count.txt").writeText(scanner.observedAdvertisements.toString())
        context.filesDir.resolve("govee-scan.json").writeText(JsonArray(found.map {d->buildJsonObject {
            put("address",d.address);put("name",d.name);put("rssi",d.rssi)
            put("manufacturerData",buildJsonObject {d.manufacturerData.forEach {(k,v)->put(k.toString(),v.joinToString(""){"%02x".format(it.toInt() and 255)})}})
        }}).toString())
    }
}
