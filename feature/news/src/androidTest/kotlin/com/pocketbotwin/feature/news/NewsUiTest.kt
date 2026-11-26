package com.pocketbotwin.feature.news

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.contracts.NewsRemote
import com.pocketbotwin.core.designsystem.PocketTheme
import kotlinx.coroutines.runBlocking
import org.junit.*

class NewsUiTest {
    @get:Rule val compose=createComposeRule()
    private lateinit var db:NewsDatabase
    private lateinit var repo:RoomNewsRepository
    private var requests=0
    @Before fun prepare()=runBlocking {
        db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(),NewsDatabase::class.java).build()
        val remote=object:NewsRemote {
            override suspend fun latest(etag:String?,lastModified:String?):NewsResponse<NewsEdition>{requests++;return NewsResponse(NewsEdition("1.0.0","test","2026-10-23","published",leadStoryId="a",articles=listOf(NewsArticle("a","a","A science discovery","Full offline article body.",category="science",source=NewsSource("Example")),NewsArticle("b","b","Technology report","Another complete article.",category="technology"))))}
            override suspend fun archive()=emptyList<NewsArchiveEntry>()
            override suspend fun edition(date:String)=error("Unexpected archive download")
        }
        repo=RoomNewsRepository(db,remote,now={1792767600000})
        repo.checkLatest(true)
    }
    @After fun close(){db.close()}
    @Test fun browseReadAndBookmarkUseCachedBody() {
        compose.setContent {PocketTheme {NewsScreen(repo)}}
        compose.waitUntil(5000){compose.onAllNodesWithText("A science discovery").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithText("A science discovery").performScrollTo().performClick()
        compose.onNodeWithText("Full offline article body.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Bookmark",useUnmergedTree=true).performClick()
        compose.waitUntil(5000){repo.state.value.marks.values.any {it.bookmarked}}
        compose.onNodeWithText("Back to news").performClick()
        compose.onNodeWithText("Search downloaded news").performScrollTo().performTextInput("Technology")
        compose.waitUntil(5000){compose.onAllNodesWithText("Technology report").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithText("Technology report").performScrollTo().assertIsDisplayed()
        Assert.assertEquals(1,requests)
    }
    @Test fun palettesAndLargeTextKeepArticleReachable() {
        var mode by mutableStateOf(ThemeMode.LIGHT)
        var language by mutableStateOf(NavigationLabelLanguage.JAPANESE)
        compose.setContent {
            val density=LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density,1.8f)) {PocketTheme(preferences=Preferences(theme=mode,navigationLabelLanguage=language)) {NewsScreen(repo)}}
        }
        for(theme in listOf(ThemeMode.LIGHT,ThemeMode.DARK,ThemeMode.EVA_UNIT_01,ThemeMode.EVA_UNIT_02,ThemeMode.EVA_UNIT_03)) {
            compose.runOnIdle {mode=theme}
            compose.onNodeWithText("A science discovery").performScrollTo().assertIsDisplayed()
        }
        compose.runOnIdle {language=NavigationLabelLanguage.CHINESE_SIMPLIFIED}
        compose.onNodeWithText("A science discovery").performScrollTo().assertIsDisplayed()
        Assert.assertEquals(1,requests)
    }
}
