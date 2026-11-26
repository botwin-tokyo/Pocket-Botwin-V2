package com.pocketbotwin.app

import android.database.sqlite.SQLiteDatabase
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import com.pocketbotwin.core.model.SleepRecord
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Reads existing private stages without updating history; results stay local to this test. */
class NativeSleepScoreDeviceTest {
    @Test fun scoresExistingCompleteNightsWithExactNativeEfficiency() {
        assumeTrue(Build.SUPPORTED_ABIS.contains("arm64-v8a"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = File(context.noBackupFilesDir, "health.db")
        val json = Json { ignoreUnknownKeys = true }
        val records = SQLiteDatabase.openDatabase(database.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT payload FROM sleep_records ORDER BY end DESC LIMIT 200", null).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val record = json.decodeFromString<SleepRecord>(cursor.getString(0))
                        if (runCatching { NativeSleepScore.epochs(record) }.isSuccess) add(record)
                        if (size == 4) break
                    }
                }
            }
        }
        assertTrue("Existing complete staged nights required for private native score replay", records.isNotEmpty())
        records.forEach { record ->
            val result = NativeSleepScore.score(context, record)
            assertEquals(result, NativeSleepScore.score(context, record))
            val epochs = NativeSleepScore.epochs(record)
            val efficiency = ((epochs.count { it != 2 }.toFloat() / epochs.size) * 100f).toInt()
            assertEquals(efficiency, result.efficiencyPercent)
            assertEquals(30, result.factors.size)
            assertNotNull("Night scoring must produce a valid score for real fixture", result.nightScore)
        }
    }
}
