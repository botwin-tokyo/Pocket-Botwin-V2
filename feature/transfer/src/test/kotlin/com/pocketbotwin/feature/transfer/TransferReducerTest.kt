package com.pocketbotwin.feature.transfer
import com.pocketbotwin.core.model.*
import org.junit.Assert.*
import org.junit.Test
class TransferReducerTest {
 private val item=TransferSummary("one","inbox","Agent","Report","2026-10-28T00:00:00Z","2026-11-28T00:00:00Z",0,0,0)
 @Test fun baselineSilentAndDuplicateEventsIdempotent() {
  val initial=TransferReducer.snapshot(TransferDisk(),listOf(item),"c1",1)
  assertEquals(setOf("one"),initial.notified)
  val event=TransferChanges(listOf(TransferEvent("e","created","one","now",item)),"c2",false)
  val next=TransferReducer.changes(initial,event,2)
  assertEquals(next,TransferReducer.changes(next,event,2));assertEquals(1,next.items.size)
 }
 @Test fun tombstoneClearsQueuedReceiptsAndDownloads() {
  val old=TransferDisk(items=listOf(item),downloads=mapOf("file" to TransferDownload("one","file")),receipts=mapOf("one" to TransferReceipt("one",opened=true)))
  val next=TransferReducer.changes(old,TransferChanges(listOf(TransferEvent("e","deleted","one","now")),"c3",false),3)
  assertTrue(next.items.isEmpty());assertTrue(next.downloads.isEmpty());assertTrue(next.receipts.isEmpty());assertEquals("c3",next.cursor)
 }
 @Test fun pathKeysCannotCollideOnUnderscores() {assertNotEquals(TransferRules.downloadKey("a_b","c"),TransferRules.downloadKey("a","b_c"))}
}
