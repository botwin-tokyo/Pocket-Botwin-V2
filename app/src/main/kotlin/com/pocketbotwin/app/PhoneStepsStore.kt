package com.pocketbotwin.app

import android.content.Context
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Separate database: this feature cannot migrate or overwrite ring/sleep records. */
class PhoneStepsStore(context:Context,name:String="phone_steps_v1.db"):SQLiteOpenHelper(context,name,null,1) {
    val serverExport=com.pocketbotwin.core.contracts.HealthExportSource {consume ->
        val db=readableDatabase;db.beginTransaction()
        try {
            var offset=0
            while(true) {
                val rows=db.rawQuery("SELECT session,date,zone,payload FROM days ORDER BY session,date,zone LIMIT 200 OFFSET ?",arrayOf(offset.toString())).use {c->buildList {
                    while(c.moveToNext())add(com.pocketbotwin.core.contracts.HealthExportRecord("phone_steps",c.getString(0)+"/"+c.getString(1)+"/"+c.getString(2),c.getString(3)))
                }}
                if(rows.isEmpty())break
                rows.forEach {consume(it)};offset+=rows.size
            }
            db.setTransactionSuccessful()
        } finally {db.endTransaction()}
    }
    private val json=Json {ignoreUnknownKeys=true;encodeDefaults=true}
    override fun onCreate(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE settings (id INTEGER PRIMARY KEY,payload TEXT NOT NULL)")
        db.execSQL("CREATE TABLE days (session TEXT NOT NULL,date TEXT NOT NULL,zone TEXT NOT NULL,payload TEXT NOT NULL,PRIMARY KEY(session,date,zone))")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int) {error("Unsupported step database version")}
    fun settings():PhoneStepSettings=readableDatabase.rawQuery("SELECT payload FROM settings WHERE id=1",null).use {
        if(it.moveToFirst())json.decodeFromString(it.getString(0)) else PhoneStepSettings()
    }
    fun updateSettings(value:PhoneStepSettings) {
        require(value.goal in 100..100000)
        writableDatabase.insertWithOnConflict("settings",null,ContentValues().apply {put("id",1);put("payload",json.encodeToString(value))},SQLiteDatabase.CONFLICT_REPLACE).also {check(it!=-1L)}
    }
    fun days():List<PhoneStepDay> = readableDatabase.rawQuery("SELECT payload FROM days ORDER BY date DESC",null).use {cursor->
        buildList {while(cursor.moveToNext())add(json.decodeFromString<PhoneStepDay>(cursor.getString(0)))}
    }
    fun replaceDays(values:List<PhoneStepDay>) {
        values.forEach(::validateStepDay)
        require(values.map {Triple(it.session,it.date,it.zone)}.distinct().size==values.size)
        val db=writableDatabase;db.beginTransaction()
        try {
            values.forEach {v->check(db.insertWithOnConflict("days",null,ContentValues().apply {
                put("session",v.session);put("date",v.date);put("zone",v.zone);put("payload",json.encodeToString(v))
            },SQLiteDatabase.CONFLICT_REPLACE)!=-1L)}
            db.setTransactionSuccessful()
        } finally {db.endTransaction()}
    }
}
