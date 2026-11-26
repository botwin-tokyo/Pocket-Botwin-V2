package com.pocketbotwin.app
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class TransferDeviceTest {
 @Test fun configureAndReceiveSyntheticFixture()=runBlocking {
  assumeTrue(InstrumentationRegistry.getArguments().getString("transferSetup")=="true")
  val app=ApplicationProvider.getApplicationContext<PocketApplication>();val controller=app.root.transfer
  val file=File(app.filesDir,"transfer-setup-private.json")
  val config=try {Json.parseToJsonElement(file.readText()).jsonObject}finally{file.delete()}
  val id=config.getValue("deliveryId").jsonPrimitive.content
  val result=controller.configure(config.getValue("url").jsonPrimitive.content,"main",config.getValue("apiKey").jsonPrimitive.content)
  assertTrue("Transfer configuration failed",result==null)
  controller.sync(manual=true)
  assertTrue("Fixture missing from inbox",controller.state.value.disk.items.any {it.id==id})
  controller.open(id)
  val detail=controller.state.value.disk.details[id]
  assertNotNull("Fixture metadata unavailable",detail)
  assertEquals("Unexpected fixture attachment count",4,detail!!.attachments.size)
  for(a in detail.attachments)controller.queue(id,a.id)
  withTimeout(150000) {controller.state.first {state->detail.attachments.all {a->state.disk.downloads[TransferRules.downloadKey(id,a.id)]?.status=="ready"}}}
  for(a in detail.attachments)assertEquals("Verified local size mismatch",a.byteLength,controller.verifiedFile(id,a.id).length())
  controller.sync(manual=true)
  File(app.filesDir,"transfer-live-result.json").writeText(buildJsonObject {put("deliveryId",id);put("verifiedFiles",detail.attachments.size);put("receiptPending",id in controller.state.value.disk.receipts)}.toString())
 }
 @Test fun savedConnectionAndFilesSurviveRestart()=runBlocking {
  assumeTrue(InstrumentationRegistry.getArguments().getString("transferVerify")=="true")
  val app=ApplicationProvider.getApplicationContext<PocketApplication>();val controller=app.root.transfer
  val receipt=Json.parseToJsonElement(File(app.filesDir,"transfer-live-result.json").readText()).jsonObject
  val id=receipt.getValue("deliveryId").jsonPrimitive.content
  withTimeout(20000){controller.state.first {it.configured}}
  val detail=controller.state.value.disk.details.getValue(id)
  for(a in detail.attachments)assertEquals(a.byteLength,controller.verifiedFile(id,a.id).length())
  controller.sync(manual=true)
  assertNull("Saved credential could not synchronize",controller.state.value.message)
 }
}
