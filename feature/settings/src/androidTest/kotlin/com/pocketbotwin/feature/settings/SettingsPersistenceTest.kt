package com.pocketbotwin.feature.settings
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.settings.data.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
@RunWith(AndroidJUnit4::class)
class SettingsPersistenceTest {
 @Test fun nameThemeAndIdentityArePersistedWithRevisionChecks()=runBlocking {
  val repo=SettingsRepository(ApplicationProvider.getApplicationContext(),demo=true)
  val before=repo.observeAssistant().first()
  val result=repo.saveAssistant(before.copy(displayName="緑"),before.revision)
  assertTrue(result is WriteResult.Saved)
  val after=repo.observeAssistant().first()
  assertEquals(before.id,after.id);assertEquals("緑",after.displayName)
  assertTrue(repo.saveAssistant(before.copy(displayName="Stale"),before.revision) is WriteResult.Conflict)
  for(theme in ThemeMode.entries) {
   val preferences=Preferences(theme=theme,dateTime=DateTimePreferences(timeZoneId="America/Toronto",use24HourTime=true))
   assertTrue(repo.savePreferences(preferences) is WriteResult.Saved)
   assertEquals(preferences,repo.observePreferences().first())
  }
 }
}
