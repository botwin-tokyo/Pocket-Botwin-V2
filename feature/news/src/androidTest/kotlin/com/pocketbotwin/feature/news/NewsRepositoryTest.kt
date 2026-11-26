package com.pocketbotwin.feature.news

import androidx.test.core.app.ApplicationProvider
import androidx.room.Room
import com.pocketbotwin.core.contracts.NewsRemote
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import org.junit.Test
import org.junit.Assert.*
import java.time.*

class NewsRepositoryTest {
    private val instant=Instant.parse("2026-10-23T15:00:00Z").toEpochMilli()
    private fun sample(date:String="2026-10-23")=NewsEdition("1.0.0","edition-$date",date,"published",articles=listOf(NewsArticle("a","a","Local headline","Complete offline body",originalUrl="https://example.com/a")))
    private class Remote(var body:NewsEdition):NewsRemote {
        var calls=0;var fail=false
        override suspend fun latest(etag:String?,lastModified:String?):NewsResponse<NewsEdition>{calls++;delay(30);if(fail)throw NewsRemoteFailure(503);return NewsResponse(body)}
        override suspend fun archive()=emptyList<NewsArchiveEntry>()
        override suspend fun edition(date:String)=body.copy(editionDate=date)
    }
    @Test fun atomicCacheSurvivesRepositoryRestartAndConcurrentEntries()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(),NewsDatabase::class.java).build()
        try {
            val remote=Remote(sample());val repo=RoomNewsRepository(db,remote,now={instant},zone={ZoneId.of("America/Toronto")})
            coroutineScope {repeat(10){launch {repo.checkLatest()}}}
            assertEquals(1,remote.calls);assertEquals("Complete offline body",repo.edition("2026-10-23")!!.articles.single().content)
            val restarted=RoomNewsRepository(db,remote,now={instant+3600_000},zone={ZoneId.of("America/Toronto")})
            restarted.checkLatest();assertEquals(1,remote.calls)
            restarted.mark(sample().articles.single(),"2026-10-23",read=true,bookmarked=true,paragraph=3,offset=10)
            assertEquals(1,restarted.search("offline",true).size)
            assertEquals(3,restarted.state.value.marks.values.single().paragraph)
        }finally{db.close()}
    }
    @Test fun failedReplacementKeepsLastCompleteEditionAndAttemptBudget()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(),NewsDatabase::class.java).build()
        try {
            var clock=instant;val remote=Remote(sample("2026-10-22"));val repo=RoomNewsRepository(db,remote,now={clock})
            repo.checkLatest();remote.body=sample().copy(articles=listOf(sample().articles.single().copy(content="x".repeat(900_001))))
            clock+=3600_000;repo.checkLatest()
            assertEquals("2026-10-22",repo.state.value.latestDate);assertNull(repo.edition("2026-10-23"))
            assertEquals(2,repo.state.value.requests)
            repo.checkLatest();assertEquals(2,remote.calls)
        }finally{db.close()}
    }
    @Test fun removingArchivePreservesBookmarkedFullBody()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(),NewsDatabase::class.java).build()
        try {
            val remote=Remote(sample());val repo=RoomNewsRepository(db,remote,now={instant})
            repo.checkLatest();repo.download("2026-10-22")
            repo.mark(sample().articles.single(),"2026-10-22",read=true,bookmarked=true,paragraph=null,offset=null)
            repo.remove("2026-10-22")
            assertNull(repo.edition("2026-10-22"));assertEquals("Complete offline body",repo.search("",true).single().article.content)
        }finally{db.close()}
    }
    @Test fun offlineEntriesAndSearchNeverCallRemote()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(),NewsDatabase::class.java).build()
        try {
            val remote=Remote(sample());val repo=RoomNewsRepository(db,remote,online={false},now={instant})
            repeat(10){repo.checkLatest()};repo.openArchive();repo.download("2026-10-22");repo.search("%_!")
            assertEquals(0,remote.calls);assertEquals(0,repo.state.value.requests)
        }finally{db.close()}
    }
    @Test fun old304DoesNotCompleteTodayAndRetryAfterSurvivesRestart()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(),NewsDatabase::class.java).build()
        try {
            var clock=instant;var calls=0
            val remote=object:NewsRemote {
                override suspend fun latest(etag:String?,lastModified:String?):NewsResponse<NewsEdition> {
                    calls++;return when(calls){1->NewsResponse(sample("2026-10-22"),etag="old");2->NewsResponse(notModified=true);else->throw NewsRemoteFailure(429,clock+86_400_000)}
                }
                override suspend fun archive()=emptyList<NewsArchiveEntry>()
                override suspend fun edition(date:String)=sample(date)
            }
            val repo=RoomNewsRepository(db,remote,now={clock})
            repo.checkLatest();clock+=3600_000;repo.checkLatest();assertEquals("2026-10-22",repo.state.value.latestDate)
            clock+=3600_000;repo.checkLatest();clock+=3600_000
            RoomNewsRepository(db,remote,now={clock}).checkLatest(true)
            assertEquals(3,calls);assertNotNull(repo.edition("2026-10-22"))
        }finally{db.close()}
    }
    @Test fun databaseAbortRollsBackPartiallyWrittenReplacement()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(),NewsDatabase::class.java).build()
        try {
            var clock=instant;val remote=Remote(sample());val repo=RoomNewsRepository(db,remote,now={clock})
            repo.checkLatest();clock+=3600_000
            db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_article BEFORE INSERT ON articles WHEN NEW.id='b' BEGIN SELECT RAISE(ABORT, 'simulated storage failure'); END")
            remote.body=sample().copy(articles=listOf(sample().articles.single().copy(content="Replacement body"),NewsArticle("b","b","Second","Second body")))
            repo.checkLatest(true)
            assertEquals("Complete offline body",repo.edition("2026-10-23")!!.articles.single().content)
            assertEquals(2,repo.state.value.requests)
        }finally{db.close()}
    }
}
