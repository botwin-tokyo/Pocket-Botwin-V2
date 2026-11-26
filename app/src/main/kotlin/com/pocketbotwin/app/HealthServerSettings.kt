package com.pocketbotwin.app

import android.content.Context
import android.util.AtomicFile
import com.pocketbotwin.adapter.healthserver.*
import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.contracts.SecretMaterial
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID

class HealthServerSettings(context:Context,private val secrets:SecretStore) {
    private val file=AtomicFile(File(context.noBackupFilesDir,"health-server-connection.json"))
    fun read():HealthServerConnection?=if(file.baseFile.exists() || File(file.baseFile.path+".bak").exists())
        HealthServerClient.json.decodeFromString<HealthServerConnection>(file.readFully().decodeToString()).also {it.validate()} else null
    suspend fun importPrivate(text:String):ServerConfiguration=withContext(Dispatchers.IO) {
        require(text.toByteArray().size<=32*1024)
        val input=HealthServerClient.json.parseToJsonElement(text).jsonObject
        fun string(key:String)=input.getValue(key).jsonPrimitive.content
        require(string("schema_version")==HealthServerClient.PROTOCOL && string("canonicalization")=="jcs-rfc8785-v1")
        require(string("api_key_header")=="X-API-Key" && string("timezone")=="UTC" && string("schedule")=="00:00")
        val previous=read()
        val next=HealthServerConnection(string("base_url").trimEnd('/'),string("source_namespace"),string("device_id"),SecretRef(UUID.randomUUID().toString()))
        next.validate()
        require(previous==null || (previous.origin==next.origin && previous.namespace==next.namespace && previous.deviceId==next.deviceId)) {"Existing health queue belongs to another connection"}
        for((name,path) in mapOf("config_url" to "/config","upload_url" to "/batches","assets_url" to "/assets"))
            require(string(name)==next.origin+HealthServerClient.ROOT+path)
        val key=string("api_key");require(key.length in 1..8192 && key.all {it.code in 33..126})
        var kept=false
        try {
            check(SecretMaterial(key.toByteArray()).use {secrets.store(next.binding(),it)} is Outcome.Success)
            val config=HealthServerClient(next,secrets).config()
            val stream=file.startWrite()
            try {stream.write(HealthServerClient.json.encodeToString(next).toByteArray());file.finishWrite(stream)} catch(e:Exception){file.failWrite(stream);throw e}
            kept=true
            config
        } finally {if(!kept)secrets.delete(next.secretRef)}
    }
}
