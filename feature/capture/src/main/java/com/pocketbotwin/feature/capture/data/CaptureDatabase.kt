package com.pocketbotwin.feature.capture.data

import android.content.Context
import androidx.room.*

@Entity(tableName="capture_operations")
data class CaptureOperationEntity(@PrimaryKey val id:String="active",val payload:String,val revision:Long,val updatedAt:Long)
@Dao interface CaptureDao {
    @Query("SELECT * FROM capture_operations WHERE id='active'") suspend fun active():CaptureOperationEntity?
    @Upsert suspend fun put(value:CaptureOperationEntity)
    @Query("DELETE FROM capture_operations WHERE id='active'") suspend fun clear()
}
@Database(entities=[CaptureOperationEntity::class],version=1,exportSchema=true)
abstract class CaptureDatabase:RoomDatabase() {
    abstract fun operations():CaptureDao
    companion object { fun open(context:Context)=Room.databaseBuilder(context.applicationContext,CaptureDatabase::class.java,"capture-v1.db").build() }
}
