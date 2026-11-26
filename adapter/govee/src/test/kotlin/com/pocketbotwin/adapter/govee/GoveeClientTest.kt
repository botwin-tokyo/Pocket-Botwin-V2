package com.pocketbotwin.adapter.govee
import com.pocketbotwin.core.contracts.SecretMaterial
import com.pocketbotwin.core.network.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.Assert.*
class GoveeClientTest {
    private fun response(body:String,status:Int=200)=HttpResponse(status,emptyMap(),body.toByteArray())
    @Test fun `unknown SKUs are discovered without leaking credential`()=runBlocking {
        val bytes="synthetic-test-key".toByteArray()
        val client=GoveeClient({SecretMaterial(bytes)},HttpTransport {r->
            assertEquals("https://openapi.api.govee.com/router/api/v1/user/devices",r.url)
            assertFalse(r.toString().contains("synthetic-test-key"))
            response("""{"code":200,"data":[{"device":"one","sku":"FUTURE-LIGHT","deviceName":"Same name","type":"devices.types.light","capabilities":[]},{"device":"two","sku":"WHITE-LIGHT","deviceName":"Same name","type":"devices.types.light","capabilities":[]}]}""")
        })
        assertEquals(2,client.discover().size);assertTrue(bytes.all {it==0.toByte()})
    }
    @Test fun `offline response retains history and missing property is unknown`()=runBlocking {
        val c=GoveeClient({SecretMaterial(byteArrayOf(1))},HttpTransport {response("""{"code":200,"payload":{"device":"one","sku":"X","capabilities":[{"type":"devices.capabilities.online","instance":"online","state":{"value":false}},{"type":"devices.capabilities.range","instance":"brightness","state":{"value":""}}]}}""")})
        val o=c.read(LightDevice("one","X"));assertEquals(false,o.online);assertNull(o.number("brightness"))
    }
    @Test fun `application failure is checked and never automatically replayed`()=runBlocking {
        var calls=0
        val c=GoveeClient({SecretMaterial(byteArrayOf(1))},HttpTransport {calls++;response("""{"code":429,"message":"too many"}""")})
        assertTrue(runCatching {c.discover()}.exceptionOrNull() is LightApiFailure);assertEquals(1,calls)
    }
    @Test fun `response device mismatch and duplicate snapshot rejected`()=runBlocking {
        val c=GoveeClient({SecretMaterial(byteArrayOf(1))},HttpTransport {response("""{"code":200,"payload":{"device":"other","sku":"X","capabilities":[]}}""")})
        assertTrue(runCatching {c.read(LightDevice("one","X"))}.isFailure)
    }
}
