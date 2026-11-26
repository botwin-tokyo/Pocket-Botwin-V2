package com.pocketbotwin.feature.health
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
@RunWith(AndroidJUnit4::class) class BodyCompositionStoreTest {
    @Test fun restartDeduplicationProfileSnapshotsAndDeletion()=runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>();val name="body-test-${java.util.UUID.randomUUID()}.db"
        fun open()=Room.databaseBuilder(context,BodyCompositionDatabase::class.java,name).build()
        var db=open()
        try {
            var store=BodyCompositionStore(db);val now=System.currentTimeMillis()
            val p=BiometricProfile("p",name="Test",heightCm=170.0,birthDate="1990-01-01",sex="female",updatedAt=now)
            store.saveProfile(p)
            val m=basicBodyMeasurement(ScaleObservation("one","test","fixture",now,now,"UTC",70.0,true,decoder="fixture",source=BodySource.MANUAL),p)
            assertTrue(store.save(m));assertFalse(store.save(m));store.updateNotes(m.id,"Test note")
            store.saveProfile(p.copy(revision=2,heightCm=175.0));db.close();db=open();store=BodyCompositionStore(db)
            val state=store.snapshot();assertEquals(2,state.profile!!.revision);assertEquals(1,state.selectedMeasurements.single().profile.revision)
            assertEquals("Test note",state.selectedMeasurements.single().notes)
            store.delete(m.id);assertTrue(store.snapshot().measurements.isEmpty())
            try {store.save(m);fail("Deleted replay must not restore a reading")}catch(expected:IllegalArgumentException){}
        } finally {db.close();context.deleteDatabase(name)}
    }
}
