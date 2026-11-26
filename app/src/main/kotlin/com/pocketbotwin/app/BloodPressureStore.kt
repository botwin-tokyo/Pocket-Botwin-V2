package com.pocketbotwin.app

import android.content.Context
import android.util.AtomicFile
import com.pocketbotwin.adapter.ihealth.Kn550LtProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.time.*

@Serializable data class BloodPressureReading(
    val id:String, val device:String, val rawHex:String, val originalRawHex:String,
    val systolic:Int, val diastolic:Int, val pulse:Int, val deviceTime:String,
    val measuredAt:Long?=null, val receivedAt:Long, val zone:String,
    val timeQuality:String="unverified_device_clock", val timeFlag:Int,
    val bodyMovement:Boolean, val cuffLoose:Boolean, val irregularHeartbeat:Boolean,
    val aliases:List<String> = emptyList(),
)
@Serializable data class BloodPressureDisk(
    val address:String?=null, val readings:List<BloodPressureReading> = emptyList(),
    val pendingExportIds: Set<String>? = null,
    val clockVerifiedAt:Long?=null, val verifiedDeviceClock:String?=null,
)
/** App-private durable history. An unknown device timestamp is never replaced with download time. */
class BloodPressureStore(context:Context) {
    private val file=AtomicFile(File(context.noBackupFilesDir,"blood-pressure.json"))
    private val json=Json { ignoreUnknownKeys=false; encodeDefaults=true }
    private val mutable=MutableStateFlow(read())
    val state=mutable.asStateFlow()
    val serverExport=com.pocketbotwin.core.contracts.HealthExportSource {consume ->
        val rows=snapshot().readings
        for(reading in rows) consume(exportRecord(reading))
    }
    private fun exportRecord(reading: BloodPressureReading) =
        com.pocketbotwin.core.contracts.HealthExportRecord("blood_pressure", reading.id, json.encodeToString(reading))

    // A file written before change tracking needs one reconciliation with the revision-aware outbox.
    private fun BloodPressureDisk.pendingIds() = pendingExportIds ?: readings.mapTo(mutableSetOf()) { it.id }

    suspend fun stagePending(stage: suspend (List<com.pocketbotwin.core.contracts.HealthExportRecord>) -> Unit) {
        val disk = snapshot()
        val ids = disk.pendingIds()
        for (page in disk.readings.filter { it.id in ids }.chunked(32)) {
            stage(page.map(::exportRecord))
            synchronized(this) {
                val current = snapshot()
                val staged = page.associateBy { it.id }
                val acknowledged = current.readings.filter { staged[it.id] == it }.map { it.id }.toSet()
                write(current.copy(pendingExportIds = current.pendingIds() - acknowledged))
            }
        }
    }
    private fun read():BloodPressureDisk {
        if(!file.baseFile.exists() && !File(file.baseFile.path+".bak").exists())return BloodPressureDisk()
        return file.openRead().use { input ->
            val bytes=input.readBytes();require(bytes.size<=16*1024*1024){"Blood-pressure history exceeds storage limit"}
            json.decodeFromString<BloodPressureDisk>(bytes.toString(Charsets.UTF_8))
        }
    }
    @Synchronized fun snapshot()=mutable.value
    private fun write(value:BloodPressureDisk) {
        val bytes=json.encodeToString(value).toByteArray();require(bytes.size<=16*1024*1024)
        val out=file.startWrite()
        try {out.write(bytes);file.finishWrite(out);mutable.value=value}catch(e:Exception){file.failWrite(out);throw e}
    }
    @Synchronized fun clockVerified(address:String,clock:LocalDateTime,at:Long) {
        write(snapshot().copy(address=address,clockVerifiedAt=at,verifiedDeviceClock=clock.toString()))
    }
    @Synchronized fun save(address:String,rows:List<Kn550LtProtocol.Reading>,receivedAt:Long,clockTrusted:Boolean,
        priorRows:List<Kn550LtProtocol.Reading>?=null,zone:ZoneId=ZoneId.systemDefault()):Int {
        val old=snapshot();val stored=old.readings.toMutableList();var added=0
        val pending = old.pendingIds().toMutableSet()
        val comparable=priorRows?.takeIf { it.size==rows.size && it.zip(rows).all { (a,b)->a.rawHex.substring(12,20)==b.rawHex.substring(12,20) } }
        for((index,row) in rows.withIndex()) {
            val alias=identity(address,row.rawHex)
            val priorAlias=comparable?.get(index)?.let { identity(address,it.rawHex) }
            val existingIndex=stored.indexOfFirst { it.id==alias || alias in it.aliases || (priorAlias!=null && (it.id==priorAlias || priorAlias in it.aliases)) }
            val existing=stored.getOrNull(existingIndex)
            // Setting today's clock does not establish the date of an unchanged old record.
            // Only new records following a previous verified clock can receive an automatic date.
            // Neither flag zero nor a rewritten history timestamp proves an older record's date.
            val baseline=old.clockVerifiedAt?.takeIf {old.address==address}
            val candidateAt=row.deviceDateTime?.atZone(zone)?.toInstant()?.toEpochMilli()
            val eligible=existing==null || existing.measuredAt!=null
            val valid=eligible && clockTrusted && baseline!=null && candidateAt!=null &&
                candidateAt>=baseline && candidateAt<=receivedAt+120_000 && row.timeFlag==0
            val at=if(valid)row.deviceDateTime?.atZone(zone)?.toInstant()?.toEpochMilli() else null
            val reading=BloodPressureReading(existing?.id?:alias,address,row.rawHex,existing?.originalRawHex?:comparable?.get(index)?.rawHex?:row.rawHex,
                row.systolicMmHg,row.diastolicMmHg,row.pulseBpm,row.rawTimestamp,
                existing?.measuredAt?:at,
                existing?.receivedAt?:receivedAt,existing?.zone?:zone.id,
                if(existing?.measuredAt!=null)existing.timeQuality else if(at!=null)"device_clock_verified" else "unverified_device_clock",
                row.timeFlag,row.bodyMovement,row.cuffLoose,row.irregularHeartbeat,
                (existing?.aliases.orEmpty()+listOfNotNull(alias,priorAlias)).distinct())
            if (existing != reading) pending.add(reading.id)
            if(existingIndex>=0)stored[existingIndex]=reading else {stored.add(reading);added++}
        }
        write(old.copy(address=address,pendingExportIds=pending,readings=stored.sortedByDescending { it.measuredAt?:it.receivedAt }));return added
    }
    @Synchronized fun confirmTime(id:String,time:LocalDateTime,zone:ZoneId=ZoneId.systemDefault()) {
        require(time.year in 2020..2099) {"Enter a year from 2020 to 2099"}
        require(zone.rules.getValidOffsets(time).size==1) {"This local time is ambiguous or skipped by a clock change"}
        require(!time.isAfter(LocalDateTime.now(zone).plusMinutes(2))) {"Measurement time cannot be in the future"}
        val old = snapshot()
        require(old.readings.any { it.id == id })
        write(old.copy(pendingExportIds=old.pendingIds() + id, readings=old.readings.map { if(it.id==id)it.copy(measuredAt=time.atZone(zone).toInstant().toEpochMilli(),zone=zone.id,timeQuality="user_confirmed") else it }))
    }
    companion object {
        fun identity(address:String,raw:String)=MessageDigest.getInstance("SHA-256").digest((address.uppercase()+":"+raw).toByteArray()).joinToString(""){"%02x".format(it)}
    }
}
