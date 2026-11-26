package com.pocketbotwin.feature.transfer
import com.pocketbotwin.core.model.*
import org.junit.*
import org.junit.rules.TemporaryFolder
class TransferFilesTest {
 @get:Rule val temp=TemporaryFolder()
 @Test fun partialResumeHashAndAtomicFinalization() {
  val files=TransferFiles(temp.newFolder());val key="a".repeat(64);val bytes="synthetic transfer".toByteArray()
  val source=temp.newFile().also {it.writeBytes(bytes)}
  val meta=TransferAttachment("file","../../escape","text/plain",bytes.size.toLong(),files.hash(source))
  files.append(key,0,bytes.copyOfRange(0,4));Assert.assertEquals(3,files.reconcile(key,3))
  files.append(key,3,bytes.copyOfRange(3,bytes.size));files.finish(key,meta)
  Assert.assertTrue(files.ready(key,meta));Assert.assertArrayEquals(bytes,files.file(key).readBytes())
 }
 @Test fun hashFailureDoesNotPublishAndZeroByteWorks() {
  val files=TransferFiles(temp.newFolder());val key="b".repeat(64)
  files.append(key,0,byteArrayOf(1))
  try {files.finish(key,TransferAttachment("f","x","application/octet-stream",1,"0".repeat(64)));Assert.fail()}catch(_:TransferFailure){}
  Assert.assertFalse(files.file(key).exists())
  val empty=temp.newFile()
  files.finish(key,TransferAttachment("f","empty","text/plain",0,files.hash(empty)))
  Assert.assertEquals(0,files.file(key).length())
 }
}
