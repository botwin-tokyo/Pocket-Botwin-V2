package com.pocketbotwin.feature.health

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*

class WorkoutMigrationTest {
    @Test fun versionFivePayloadsSurviveAdditiveMigration()=runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val file=java.io.File(context.cacheDir,"workout-migration-${System.nanoTime()}.db")
        val schema=InstrumentationRegistry.getInstrumentation().context.assets.open("com.pocketbotwin.feature.health.HealthDatabase/5.json").bufferedReader().use {JSONObject(it.readText()).getJSONObject("database")}
        val payload="""{"id":"old-bike","startedAt":1000,"startedElapsed":20,"bootId":"old","state":"COMPLETED","durationMillis":60000,"notes":"preserve"}"""
        SQLiteDatabase.openOrCreateDatabase(file,null).use {old->
            val entities=schema.getJSONArray("entities")
            for(i in 0 until entities.length()) {
                val e=entities.getJSONObject(i);val table=e.getString("tableName")
                old.execSQL(e.getString("createSql").replace("\${TABLE_NAME}",table))
                val indexes=e.optJSONArray("indices") ?: org.json.JSONArray()
                for(j in 0 until indexes.length())old.execSQL(indexes.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}",table))
            }
            old.execSQL("INSERT INTO workouts(id,payload) VALUES(?,?)",arrayOf("old-bike",payload));old.version=5
        }
        val upgraded=Room.databaseBuilder(context,HealthDatabase::class.java,file.absolutePath).addMigrations(HEALTH_MIGRATION_5_6).build()
        try {
            val rows=upgraded.workoutDao().all();assertEquals(1,rows.size);assertEquals(payload,rows.single().payload)
            assertNull(upgraded.workoutDao().details("old-bike"))
        } finally {upgraded.close();file.delete()}
    }
}
