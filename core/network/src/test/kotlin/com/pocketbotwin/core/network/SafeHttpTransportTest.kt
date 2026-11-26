package com.pocketbotwin.core.network
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URL
import java.security.cert.Certificate
import java.util.concurrent.CountDownLatch
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
class SafeHttpTransportTest {
    private class Connection(val status:Int=200,val bytes:ByteArray="ok".toByteArray(),val failTls:Boolean=false,val block:Boolean=false):HttpsURLConnection(URL("https://example.test")) {
        val disconnected=CountDownLatch(1);val reading=CountDownLatch(1);var readBody=false
        override fun disconnect(){disconnected.countDown()}
        override fun usingProxy()=false
        override fun connect(){}
        override fun getCipherSuite()="TLS_AES_256_GCM_SHA384"
        override fun getLocalCertificates():Array<Certificate>?=null
        override fun getServerCertificates():Array<Certificate> = emptyArray()
        override fun getResponseCode():Int { if(failTls)throw SSLHandshakeException("untrusted test certificate");return status }
        override fun getHeaderFields():Map<String,List<String>> = emptyMap()
        override fun getInputStream():InputStream {readBody=true;return if(!block)ByteArrayInputStream(bytes) else object:InputStream(){override fun read():Int {reading.countDown();disconnected.await();return -1}} }
        override fun getErrorStream():InputStream?=ByteArrayInputStream(bytes)
    }
    @Test fun `redirect is rejected without reading body or forwarding authorization`()= runBlocking {
        val connection=Connection(302);var opens=0
        val transport=SafeHttpTransport { opens++;connection }
        val error=runCatching { transport.execute(HttpRequest("https://example.test",headers=mapOf("Authorization" to "Bearer test-value"))) }.exceptionOrNull()
        assertEquals("REDIRECT_REJECTED",(error as TransportException).safeCode);assertEquals(1,opens)
        assertFalse(connection.instanceFollowRedirects);assertFalse(connection.readBody);assertEquals(0,connection.disconnected.count)
    }
    @Test fun `TLS verification error is not bypassed or retried`()=runBlocking {
        val connection=Connection(failTls=true);var opens=0
        assertTrue(runCatching { SafeHttpTransport { opens++;connection }.execute(HttpRequest("https://example.test")) }.exceptionOrNull() is SSLHandshakeException)
        assertEquals(1,opens);assertFalse(connection.readBody)
    }
    @Test fun `not modified is accepted only by explicit conditional caller`()=runBlocking {
        val denied=runCatching {SafeHttpTransport {Connection(304,ByteArray(0))}.execute(HttpRequest("https://example.test"))}.exceptionOrNull()
        assertEquals("REDIRECT_REJECTED",(denied as TransportException).safeCode)
        val allowed=SafeHttpTransport {Connection(304,ByteArray(0))}.execute(HttpRequest("https://example.test",allowNotModified=true))
        assertEquals(304,allowed.status)
    }
    @Test fun `bounded response rejects excess bytes`()=runBlocking {
        val error=runCatching { SafeHttpTransport { Connection(bytes=ByteArray(10)) }.execute(HttpRequest("https://example.test",maxResponseBytes=9)) }.exceptionOrNull()
        assertEquals("RESPONSE_TOO_LARGE",(error as TransportException).safeCode)
    }
    @Test fun `cancellation disconnects blocked read`()=runBlocking {
        val connection=Connection(block=true)
        val task=launch { SafeHttpTransport { connection }.execute(HttpRequest("https://example.test")) }
        withContext(Dispatchers.IO) { assertTrue(connection.reading.await(5,java.util.concurrent.TimeUnit.SECONDS)) }
        withTimeout(5000) {task.cancelAndJoin()}
        assertEquals(0,connection.disconnected.count)
    }
}
