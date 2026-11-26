package com.pocketbotwin.feature.transfer
import com.pocketbotwin.core.model.*
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

class TransferFiles(val directory:File) {
    init { directory.mkdirs() }
    fun file(key:String,partial:Boolean=false):File {
        require(key.matches(Regex("[a-f0-9]{64}")))
        return File(directory,key+if(partial)".part" else ".bin")
    }
    fun hash(file:File):String {val digest=MessageDigest.getInstance("SHA-256");file.inputStream().use {input->val buffer=ByteArray(65536);while(true){val n=input.read(buffer);if(n<0)break;digest.update(buffer,0,n)}};return digest.digest().joinToString(""){"%02x".format(it)}}
    fun ready(key:String,meta:TransferAttachment)=file(key).let {it.isFile && it.length()==meta.byteLength && hash(it)==meta.sha256}
    fun append(key:String,offset:Long,bytes:ByteArray) {
        RandomAccessFile(file(key,true),"rw").use { f->require(f.length()==offset);f.seek(offset);f.write(bytes);f.fd.sync() }
    }
    fun reconcile(key:String,recorded:Long):Long {
        val partial=file(key,true)
        if(!partial.exists())return 0
        val safe=minOf(recorded,partial.length())
        RandomAccessFile(partial,"rw").use {it.setLength(safe)}
        return safe
    }
    fun finish(key:String,meta:TransferAttachment) {
        val partial=file(key,true)
        if(meta.byteLength==0L && !partial.exists())partial.createNewFile()
        if(partial.length()!=meta.byteLength || hash(partial)!=meta.sha256) {partial.delete();throw TransferFailure("HASH_MISMATCH")}
        Files.move(partial.toPath(),file(key).toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
    }
    fun remove(key:String) {file(key).delete();file(key,true).delete()}
    fun prune(keys:Set<String>) {directory.listFiles().orEmpty().forEach {f->if(f.name.substringBefore('.') !in keys && f.isFile)f.delete()}}
    fun canReserve(bytes:Long):Boolean = directory.usableSpace>=bytes+16*1024*1024 && directory.listFiles().orEmpty().sumOf {it.length()}+bytes<=1024L*1024*1024
}
