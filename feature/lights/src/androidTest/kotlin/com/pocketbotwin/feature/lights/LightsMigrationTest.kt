package com.pocketbotwin.feature.lights

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import com.pocketbotwin.core.model.LightRoute

class LightsMigrationTest {
    @Test fun versionOneCacheSurvivesTransportMigration()=runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>();val name="lights_migration_fixture.db"
        context.deleteDatabase(name)
        val file=context.getDatabasePath(name);file.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file,null).use {db->
            db.execSQL("CREATE TABLE lights_documents (scope TEXT NOT NULL, `key` TEXT NOT NULL, body TEXT NOT NULL, PRIMARY KEY(scope,`key`))")
            db.execSQL("INSERT INTO lights_documents VALUES (?,?,?)",arrayOf("account","00000","""{"local":{"light":{"selected":true,"alias":"Desk"}},"groups":[{"id":"g","name":"Room","members":["light"]}]}"""))
            db.version=1
        }
        val db=Room.databaseBuilder(context,LightsDatabase::class.java,name).addMigrations(LightsDatabase.MIGRATION_1_2).build()
        try {
            val store=LightsStore(db);val saved=store.load("account")
            assertEquals("Desk",saved.local["light"]!!.alias);assertEquals(LightRoute.CLOUD,saved.local["light"]!!.route)
            assertEquals("Room",saved.groups.single().name);assertTrue(saved.bindings.isEmpty())
            store.save("account",saved);assertTrue(db.lights().rows("account").all {it.formatVersion==2})
        }finally {db.close();context.deleteDatabase(name)}
    }
}
