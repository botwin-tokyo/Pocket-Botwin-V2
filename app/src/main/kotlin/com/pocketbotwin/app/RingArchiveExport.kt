package com.pocketbotwin.app

import android.content.Context
import java.io.File
import java.io.DataInputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.*

/** Exports immutable completed payloads only; incomplete packet journals are never claimed complete. */
internal object RingArchiveExport {
    fun export(context:Context,output:OutputStream):Int {
        val root=File(context.noBackupFilesDir,"sleep-history")
        val files=root.listFiles().orEmpty().filter {it.isDirectory}.flatMap {dir ->
            dir.listFiles().orEmpty().filter {it.name.matches(Regex("[0-9a-f]{64}\\.bin"))}.map {dir to it}
        }
        require(files.sumOf {it.second.length()}<=64L*1024*1024) {"Archive export exceeds 64 MiB"}
        val manifest=mutableListOf<JsonObject>()
        ZipOutputStream(output).use {zip ->
            files.forEach {(dir,file)->
                require(file.length() in 2..4L*1024*1024)
                val bytes=file.readBytes()
                val digest=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
                require(digest==file.nameWithoutExtension) {"Original archive integrity failure"}
                val device=DataInputStream(File(dir,"packets.bin").inputStream()).use {
                    require(it.readUTF()=="PocketBotwin-history-v1");it.readUTF()
                }
                val path="${dir.name}/${file.name}"
                zip.putNextEntry(ZipEntry(path));zip.write(bytes);zip.closeEntry()
                manifest+=buildJsonObject {put("path",path);put("sha256",digest);put("bytes",bytes.size);put("device",device)}
            }
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(buildJsonObject {put("format","PocketBotwin-ring-originals-v1");put("payloads",JsonArray(manifest));put("note","Completed immutable payloads only. Partial packet journals and private algorithm assets remain on the phone.")}.toString().toByteArray())
            zip.closeEntry()
        }
        return files.size
    }
}
