package com.pocketbotwin.feature.transfer
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import androidx.room.Room
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
class TransferStoreTest {
 @Test fun atomicCursorAndScopedStateSurviveReopening()=runBlocking {
  val context=ApplicationProvider.getApplicationContext<Context>()
  val name="transfer-test-"+java.util.UUID.randomUUID()+".db"
  fun open()=Room.databaseBuilder(context,TransferDatabase::class.java,name).build()
  val item=TransferSummary("id","inbox","Agent","Synthetic","2026-10-28T00:00:00Z","2026-11-28T00:00:00Z",0,0,0)
  var db=open()
  try {
   TransferStore(db.dao()).write("scope-a",TransferDisk(items=listOf(item),cursor="checkpoint",receipts=mapOf("id" to TransferReceipt("id",opened=true))))
   db.close();db=open()
   val store=TransferStore(db.dao());val disk=store.read("scope-a")
   assertEquals("checkpoint",disk.cursor);assertEquals(1,disk.items.size);assertTrue(disk.receipts.getValue("id").opened)
   assertTrue(store.read("scope-b").items.isEmpty())
   store.delete("scope-a");assertNull(store.read("scope-a").cursor)
  } finally {db.close();context.deleteDatabase(name)}
 }
}
