package com.pocketbotwin.feature.shopping

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ShoppingPersistenceTest {
    @Test fun atomicSnapshotAndOutboxSurviveReopenAndStayEndpointScoped()=runBlocking {
        val context=ApplicationProvider.getApplicationContext<android.content.Context>()
        val name="shopping-test-${java.util.UUID.randomUUID()}.db"
        fun open()=Room.databaseBuilder(context,ShoppingDatabase::class.java,name).build()
        val change=ShoppingWrite("shopping-test-key","createList","list",values=buildJsonObject{put("name","Groceries")})
        val value=ShoppingDisk(pending=listOf(change),selectedId="list")
        var db=open()
        try {
            ShoppingStore(db).save("endpoint-a",value);db.close();db=open()
            assertEquals(value,ShoppingStore(db).load("endpoint-a"))
            assertEquals(ShoppingDisk(),ShoppingStore(db).load("endpoint-b"))
        } finally {db.close();context.deleteDatabase(name)}
    }
}
