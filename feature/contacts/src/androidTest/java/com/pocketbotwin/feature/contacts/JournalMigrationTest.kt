package com.pocketbotwin.feature.contacts

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.feature.contacts.data.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Uses the actual exported first-release schema, then Room validates the shipped migration. */
@RunWith(AndroidJUnit4::class)
class JournalMigrationTest {
    @Test fun versionOneUpgradesWithoutResetAndNewWritesHaveJournal() = runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val name="contacts-migration-${System.nanoTime()}.db"
        val file=context.getDatabasePath(name);file.parentFile!!.mkdirs()
        val asset="com.pocketbotwin.feature.contacts.data.ContactsDatabase/1.json"
        val schema=Json.parseToJsonElement(InstrumentationRegistry.getInstrumentation().context.assets.open(asset).bufferedReader().use { it.readText() }).jsonObject.getValue("database").jsonObject
        SQLiteDatabase.openOrCreateDatabase(file,null).use { sqlite ->
            schema.getValue("entities").jsonArray.forEach { entity ->
                val value=entity.jsonObject;val table=value.getValue("tableName").jsonPrimitive.content
                sqlite.execSQL(value.getValue("createSql").jsonPrimitive.content.replace("${"$"}{TABLE_NAME}",table))
                value["indices"]?.jsonArray?.forEach { index ->sqlite.execSQL(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("${"$"}{TABLE_NAME}",table)) }
            }
            val names=mutableListOf<String>();val values=mutableListOf<String>()
            sqlite.rawQuery("PRAGMA table_info(contacts)",null).use { cursor ->while(cursor.moveToNext()) {
                val column=cursor.getString(1);names+=column
                values+=when { column=="id"->"'record'"; column=="payload"->"'{}'";cursor.getString(2)=="TEXT"->"'retained'";column=="revision"->"1";else->"0" }
            } }
            sqlite.execSQL("INSERT INTO contacts (${names.joinToString()}) VALUES(${values.joinToString()})")
            sqlite.version=1
        }
        val database=Room.databaseBuilder(context,ContactsDatabase::class.java,name).addMigrations(ContactsJournalSchema.migration).addCallback(ContactsJournalSchema.callback).build()
        try {
            val initial=database.journal().changes(-1,100)
            assertEquals(1,initial.size);assertEquals("record",initial.single().recordId)
            database.openHelper.writableDatabase.execSQL("UPDATE contacts SET revision=2,payload='saved' WHERE id='record'")
            assertEquals(2,database.journal().changes(-1,100).size)
        } finally { database.close();context.deleteDatabase(name) }
    }
}
