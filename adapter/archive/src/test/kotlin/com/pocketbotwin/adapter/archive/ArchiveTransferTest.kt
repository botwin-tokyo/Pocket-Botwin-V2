package com.pocketbotwin.adapter.archive
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
class ArchiveTransferTest {
 private val secrets=object:SecretStore {
  override suspend fun read(binding:CredentialBinding):Outcome<SecretMaterial> {assertEquals(ArchiveTransferClient.PROTOCOL,binding.protocol);return Outcome.Success(SecretMaterial("synthetic".toByteArray()))}
  override suspend fun store(binding:CredentialBinding,material:SecretMaterial)=Outcome.Success(Unit)
  override suspend fun delete(ref:SecretRef)=Outcome.Success(Unit)
 }
 private fun client(transport:HttpTransport)=ArchiveTransferClient(EndpointIdentity("https://archive.example","/phone-transfer/v1"),SecretRef("test"),"main",secrets,transport)
 @Test fun deployedStringVersionAndInboxArrayAreAccepted()=runTest {
  val c=client {HttpResponse(200,emptyMap(),"""{"ok":true,"result":{"apiVersion":"1","enabled":true,"pushEnabled":false,"inboxes":[{"id":"main","displayName":"Pocket Botwin"}],"limits":{"chunkBytes":4194304}}}""".toByteArray())}
  assertEquals("main",c.capabilities().defaultInboxId)
 }
 @Test fun listUsesSeparateBindingAndMount()=runTest {
  val c=client {r->assertEquals("https://archive.example/phone-transfer/v1/inboxes/main/deliveries",r.url);assertEquals("Bearer synthetic",r.headers["Authorization"]);HttpResponse(200,emptyMap(),"""{"ok":true,"result":{"items":[],"nextCursor":null,"syncCursor":"checkpoint"}}""".toByteArray())}
  assertEquals("checkpoint",c.page(null).syncCursor)
 }
 @Test fun rejectsWrongRangeWithoutReturningBytes()=runTest {
  val a=TransferAttachment("file","f.bin","application/octet-stream",10,"0".repeat(64))
  val c=client {HttpResponse(200,emptyMap(),ByteArray(5))}
  try {c.chunk("delivery",a,0,5);fail()}catch(e:TransferFailure){assertEquals("RANGE_INVALID",e.code)}
  val good=client {r->assertEquals("bytes=0-4",r.headers["Range"]);HttpResponse(206,mapOf("Content-Range" to listOf("bytes 0-4/10"),"ETag" to listOf("tag")),ByteArray(5))}
  assertEquals(5,good.chunk("delivery",a,0,5).bytes.size)
 }
 @Test fun rateLimitSuppressesFurtherCallsAndDoesNotExposeBody()=runTest {
  var calls=0;val c=client {calls++;HttpResponse(429,mapOf("Retry-After" to listOf("60")),"private".toByteArray())}
  repeat(2){try {c.capabilities();fail()}catch(e:TransferFailure){assertEquals("RATE_LIMITED",e.code)}}
  assertEquals(1,calls)
 }
}
