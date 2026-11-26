package com.pocketbotwin.feature.news

import android.content.Context
import androidx.room.*

@Entity(tableName="editions") data class EditionRow(@PrimaryKey val date:String,val metadata:String,val count:Int,val savedAt:Long,val bytes:Long,val pinned:Boolean=false)
@Entity(tableName="articles",primaryKeys=["date","id"],indices=[Index("storyKey")]) data class ArticleRow(val date:String,val id:String,val storyKey:String,val payload:String,val searchText:String)
@Entity(tableName="marks") data class MarkRow(@PrimaryKey val key:String,val payload:String)
@Entity(tableName="saved") data class SavedRow(@PrimaryKey val key:String,val date:String,val payload:String,val searchText:String)
@Entity(tableName="settings") data class NewsSetting(@PrimaryKey val key:String,val value:String)
@Dao interface NewsDao {
    @Query("SELECT * FROM editions ORDER BY date DESC") suspend fun editions():List<EditionRow>
    @Query("SELECT * FROM editions WHERE date=:date") suspend fun edition(date:String):EditionRow?
    @Query("SELECT * FROM articles WHERE date=:date") suspend fun articles(date:String):List<ArticleRow>
    @Query("SELECT * FROM marks") suspend fun marks():List<MarkRow>
    @Query("SELECT * FROM saved") suspend fun saved():List<SavedRow>
    @Query("SELECT COALESCE(SUM(length(CAST(payload AS BLOB))+length(CAST(searchText AS BLOB))),0) FROM saved") suspend fun savedBytes():Long
    @Query("SELECT * FROM articles WHERE searchText LIKE :query ESCAPE '!' LIMIT 200") suspend fun search(query:String):List<ArticleRow>
    @Query("SELECT * FROM saved WHERE searchText LIKE :query ESCAPE '!' LIMIT 200") suspend fun searchSaved(query:String):List<SavedRow>
    @Query("SELECT value FROM settings WHERE `key`=:key") suspend fun setting(key:String):String?
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun put(row:EditionRow)
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun putArticles(rows:List<ArticleRow>)
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun put(row:MarkRow)
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun put(row:SavedRow)
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun put(row:NewsSetting)
    @Query("DELETE FROM articles WHERE date=:date") suspend fun deleteArticles(date:String)
    @Query("DELETE FROM editions WHERE date=:date") suspend fun deleteEdition(date:String)
    @Query("DELETE FROM saved WHERE `key`=:key") suspend fun deleteSaved(key:String)
}
@Database(entities=[EditionRow::class,ArticleRow::class,MarkRow::class,SavedRow::class,NewsSetting::class],version=1,exportSchema=true)
abstract class NewsDatabase:RoomDatabase() {
    abstract fun news():NewsDao
    companion object {fun open(context:Context, name:String="news_v1.db")=Room.databaseBuilder(context.applicationContext,NewsDatabase::class.java,name).build()}
}
