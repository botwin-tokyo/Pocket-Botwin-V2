package com.pocketbotwin.core.contracts

import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.StateFlow

interface NewsRemote {
    suspend fun latest(etag:String?=null,lastModified:String?=null):NewsResponse<NewsEdition>
    suspend fun archive():List<NewsArchiveEntry>
    suspend fun edition(date:String):NewsEdition
}
interface NewsRepository {
    val state:StateFlow<NewsShelf>
    suspend fun load()
    suspend fun checkLatest(explicit:Boolean=false)
    suspend fun edition(date:String):NewsEdition?
    suspend fun openArchive()
    suspend fun download(date:String)
    suspend fun mark(article:NewsArticle,date:String,read:Boolean?=null,bookmarked:Boolean?=null,paragraph:Int?=null,offset:Int?=null)
    suspend fun search(query:String,bookmarksOnly:Boolean=false):List<NewsHit>
    suspend fun pin(date:String,pinned:Boolean)
    suspend fun remove(date:String)
    suspend fun trim()
}
