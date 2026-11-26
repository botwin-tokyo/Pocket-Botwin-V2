package com.pocketbotwin.feature.breathing

import android.content.Context
import android.content.ContentValues
import android.database.sqlite.*
import com.pocketbotwin.core.contracts.BreathingRepository
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class BreathingStore(context:Context):BreathingRepository {
    fun close()=helper.close()
    val serverExport=com.pocketbotwin.core.contracts.HealthExportSource {consume -> withContext(Dispatchers.IO) {lock.withLock {
        val db=helper.readableDatabase;db.beginTransaction()
        try {
            var offset=0
            while(true) {
                val page=db.rawQuery("SELECT id,payload FROM sessions ORDER BY id LIMIT 100 OFFSET ?",arrayOf(offset.toString())).use {c->buildList {
                    while(c.moveToNext())add(com.pocketbotwin.core.contracts.HealthExportRecord("breathing",c.getString(0),c.getString(1)))
                }}
                if(page.isEmpty())break
                page.forEach {consume(it)};offset+=page.size
            }
            db.rawQuery("SELECT id FROM server_deleted ORDER BY id",null).use {c ->
                while(c.moveToNext())consume(com.pocketbotwin.core.contracts.HealthExportRecord("breathing",c.getString(0),"{}",true))
            }
            db.setTransactionSuccessful()
        } finally {db.endTransaction()}
    }}}
    private val json=Json {ignoreUnknownKeys=true;encodeDefaults=true}
    private val lock=Mutex()
    private val helper=object:SQLiteOpenHelper(context.applicationContext,File(context.noBackupFilesDir,"breathing.db").absolutePath,null,2) {
        override fun onCreate(db:SQLiteDatabase) {
            db.execSQL("CREATE TABLE server_deleted(id TEXT PRIMARY KEY)")
            db.execSQL("CREATE TABLE sessions(id TEXT PRIMARY KEY, fingerprint TEXT UNIQUE, summary TEXT NOT NULL, payload TEXT NOT NULL)")
            db.execSQL("CREATE TABLE notes(id TEXT PRIMARY KEY, payload TEXT NOT NULL)")
            db.execSQL("CREATE TABLE reminders(id TEXT PRIMARY KEY, payload TEXT NOT NULL)")
            db.execSQL("CREATE TABLE receipts(id INTEGER PRIMARY KEY AUTOINCREMENT, at INTEGER NOT NULL, imported INTEGER NOT NULL)")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int){
            if(old==1 && new==2)db.execSQL("CREATE TABLE server_deleted(id TEXT PRIMARY KEY)")
            else error("Unsupported breathing database version; data retained")
        }
    }
    private val mutableSessions=MutableStateFlow<List<BreathSummary>>(emptyList())
    private val mutableNotes=MutableStateFlow<List<BreathNote>>(emptyList())
    private val mutableReminders=MutableStateFlow<List<BreathReminder>>(emptyList())
    override val sessions=mutableSessions.asStateFlow();override val notes=mutableNotes.asStateFlow();override val reminders=mutableReminders.asStateFlow()
    private fun rows(table:String,column:String="payload")=helper.readableDatabase.rawQuery("SELECT $column FROM $table",null).use {c->buildList {while(c.moveToNext())add(c.getString(0))}}
    private fun refresh() {
        mutableSessions.value=rows("sessions","summary").map {json.decodeFromString<BreathSummaryRecord>(it).value()}.sortedByDescending {it.at}
        mutableNotes.value=rows("notes").map {json.decodeFromString<BreathNote>(it)}.sortedByDescending {it.at}
        mutableReminders.value=rows("reminders").map {json.decodeFromString<BreathReminder>(it)}
    }
    private suspend fun <T> locked(block:()->T):T=withContext(Dispatchers.IO){lock.withLock {block()}}
    override suspend fun load()=locked {refresh()}
    override suspend fun get(id:String)=locked {helper.readableDatabase.rawQuery("SELECT payload FROM sessions WHERE id=?",arrayOf(id)).use {c->if(c.moveToFirst())json.decodeFromString<BreathSession>(c.getString(0)) else null}}
    private fun put(s:BreathSession) {
        s.validate();val summary=s.summary()
        helper.writableDatabase.insertOrThrow("sessions",null,ContentValues().apply {put("id",s.id);put("fingerprint",s.fingerprint);put("summary",json.encodeToString(BreathSummaryRecord(summary)));put("payload",json.encodeToString(s))})
    }
    override suspend fun save(session:BreathSession)=locked {
        session.validate();val db=helper.writableDatabase;db.beginTransaction()
        try {db.delete("sessions","id=?",arrayOf(session.id));put(session);db.setTransactionSuccessful()}finally {db.endTransaction()};refresh()
    }
    private fun getNow(id:String)=helper.readableDatabase.rawQuery("SELECT payload FROM sessions WHERE id=?",arrayOf(id)).use {c->if(c.moveToFirst())json.decodeFromString<BreathSession>(c.getString(0)) else null}
    suspend fun saveCapture(session:BreathSession)=locked {
        val db=helper.writableDatabase;db.beginTransaction()
        try {val old=getNow(session.id);val merged=session.copy(notes=old?.notes?:session.notes,tags=old?.tags?:session.tags,title=old?.title?:session.title,contextHistory=old?.contextHistory.orEmpty(),trials=session.trials.map {t->t.copy(notes=old?.trials?.find {it.id==t.id}?.notes?:t.notes)});merged.validate();db.delete("sessions","id=?",arrayOf(session.id));put(merged);db.setTransactionSuccessful()}finally {db.endTransaction()};refresh()
    }
    override suspend fun updateContext(id:String,notes:String,tags:List<String>,title:String?)=locked {
        val db=helper.writableDatabase;db.beginTransaction()
        try {val old=requireNotNull(getNow(id)){"Session was deleted"};val newTitle=title?:old.title;val history=if(old.notes!=notes||old.tags!=tags||old.title!=newTitle)(old.contextHistory+BreathContextRevision(old.updatedAt,old.notes,old.tags,title=old.title)).takeLast(50) else old.contextHistory;val next=old.copy(title=newTitle,notes=notes,tags=tags,updatedAt=System.currentTimeMillis(),contextHistory=history);next.validate();db.delete("sessions","id=?",arrayOf(id));put(next);db.setTransactionSuccessful()}finally {db.endTransaction()};refresh()
    }
    override suspend fun updateTrialNote(id:String,trialId:String,notes:String)=locked {
        val db=helper.writableDatabase;db.beginTransaction()
        try {
            val old=requireNotNull(getNow(id)){"Session was deleted"};val trial=requireNotNull(old.trials.find {it.id==trialId}){"Trial was deleted"}
            val history=if(trial.notes!=notes)(old.contextHistory+BreathContextRevision(old.updatedAt,trial.notes,trialId=trialId)).takeLast(50) else old.contextHistory
            val next=old.copy(trials=old.trials.map {if(it.id==trialId)it.copy(notes=notes) else it},updatedAt=System.currentTimeMillis(),contextHistory=history)
            next.validate();db.delete("sessions","id=?",arrayOf(id));put(next);db.setTransactionSuccessful()
        } finally {db.endTransaction()};refresh()
    }
    override suspend fun importSessions(sessions:List<BreathSession>):Int=locked {
        require(sessions.size<=10000);sessions.forEach {it.validate()};val db=helper.writableDatabase;var count=0;db.beginTransaction()
        try {sessions.forEach {s->val exists=db.rawQuery("SELECT id FROM sessions WHERE id=? OR fingerprint=?",arrayOf(s.id,s.fingerprint)).use {it.moveToFirst()};if(!exists){put(s);count++}}
            db.insertOrThrow("receipts",null,ContentValues().apply {put("at",System.currentTimeMillis());put("imported",count)});db.setTransactionSuccessful()
        }finally {db.endTransaction()};refresh();count
    }
    override suspend fun delete(id:String)=locked {
        val db=helper.writableDatabase;db.beginTransaction()
        try {db.execSQL("INSERT OR IGNORE INTO server_deleted(id) VALUES (?)",arrayOf(id));db.delete("sessions","id=?",arrayOf(id));rows("notes").map {json.decodeFromString<BreathNote>(it)}.filter {id in it.sessionIds}.forEach {n->putSmall("notes",n.id,json.encodeToString(n.copy(sessionIds=n.sessionIds-id)))};db.setTransactionSuccessful()}finally {db.endTransaction()};refresh()
    }
    private fun putSmall(table:String,id:String,payload:String){helper.writableDatabase.insertWithOnConflict(table,null,ContentValues().apply {put("id",id);put("payload",payload)},SQLiteDatabase.CONFLICT_REPLACE)}
    override suspend fun note(note:BreathNote)=locked {require(note.text.isNotBlank()&&note.text.length<=20000&&note.at>0);putSmall("notes",note.id,json.encodeToString(note));refresh()}
    override suspend fun deleteNote(id:String)=locked {helper.writableDatabase.delete("notes","id=?",arrayOf(id));refresh()}
    override suspend fun reminder(rule:BreathReminder)=locked {rule.next(System.currentTimeMillis(),java.time.ZoneId.systemDefault());putSmall("reminders",rule.id,json.encodeToString(rule));refresh()}
    override suspend fun deleteReminder(id:String)=locked {helper.writableDatabase.delete("reminders","id=?",arrayOf(id));refresh()}
}
@kotlinx.serialization.Serializable private data class BreathSummaryRecord(val id:String,val at:Long,val title:String,val source:String,val status:String,val metrics:Map<String,Double>,val tags:List<String>,val trialCount:Int,val context:String="") {
    constructor(s:BreathSummary):this(s.id,s.at,s.title,s.source,s.status,s.metrics,s.tags,s.trialCount,s.context)
    fun value()=BreathSummary(id,at,title,source,status,metrics,tags,trialCount,context)
}
