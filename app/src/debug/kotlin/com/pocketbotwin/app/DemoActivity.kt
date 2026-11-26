package com.pocketbotwin.app
import android.os.Bundle
import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.home.*
import com.pocketbotwin.feature.calendar.data.*
import com.pocketbotwin.feature.calendar.ui.CalendarScreen
import com.pocketbotwin.feature.lists.data.*
import com.pocketbotwin.feature.lists.ui.ListsScreen
import com.pocketbotwin.feature.notes.data.*
import com.pocketbotwin.feature.notes.ui.NotesScreen
import com.pocketbotwin.feature.contacts.data.*
import com.pocketbotwin.feature.contacts.ui.ContactsScreen
/** Debug-only, explicitly launched visual fixture. It cannot connect to a real service. */
class DemoActivity:ComponentActivity() {
 override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState);enableEdgeToEdge()
  val stores=DemoStores.get(applicationContext)
  setContent {
   var dark by rememberSaveable { mutableStateOf(intent.getBooleanExtra("dark",false)) }
   var selected by rememberSaveable { mutableStateOf(TerminalDestination.Home) }
   var ready by remember { mutableStateOf(false) }
   var seedError by remember { mutableStateOf<String?>(null) }
   LaunchedEffect(Unit){try{
    DemoHomeFixtures.seed(stores.home)
    if(stores.calendar.get(RecordId("demo-event"))==null)stores.calendar.save(CalendarEvent(RecordId("demo-event"),"Design review",EventSchedule.Timed(1790776800000L,1790780400000L,"UTC")),0)
    ready=true
   }catch(_:Exception){seedError="Demo fixtures could not be opened. Normal local data was not changed."}}
   PocketTheme(dark) {
    SideEffect { enableEdgeToEdge(statusBarStyle=if(dark) androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT) else androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT,android.graphics.Color.TRANSPARENT),navigationBarStyle=if(dark) androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT) else androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT,android.graphics.Color.TRANSPARENT)) }
    TerminalScaffold(selected,{selected=it},modifier=Modifier.fillMaxSize()) {
     Surface(color=PocketTheme.colors.rail,contentColor=PocketTheme.colors.onRailSelected){Text("DEMO · ISOLATED SAMPLE DATA · NO NETWORK",style=MaterialTheme.typography.labelSmall,modifier=Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=4.dp))}
     Box(Modifier.weight(1f)) {
      if(seedError!=null)InlineError(seedError!!) else if(!ready)CircularProgressIndicator() else when(selected){
       TerminalDestination.Home->HomeScreen(stores.home,AssistantProfile().displayName,profileLabel="Demo snapshot",connectionHealth=ConnectionHealth(ConnectionStatus.OFFLINE,stale=false),onOpenCalendar={selected=TerminalDestination.Calendar},onOpenNotes={selected=TerminalDestination.Notes},onOpenSettings={selected=TerminalDestination.Settings},onOpenRecord={ref->selected=if(ref.kind==RecordKind.CALENDAR_EVENT)TerminalDestination.Calendar else TerminalDestination.Notes},onAttachment={selected=TerminalDestination.Settings},onVoice={selected=TerminalDestination.Settings})
       TerminalDestination.Breathing->Text("Breathing: open the normal app for tests and notes")
       TerminalDestination.Health->Text("Health preview: no sensor data in this isolated demo")
       TerminalDestination.Lights->Text("Lights: open the normal app to connect Govee")
       TerminalDestination.Transfer->com.pocketbotwin.feature.transfer.TransferScreen(com.pocketbotwin.core.model.TransferUiState(),null,{}, {}, {}, {}, {}, {_,_,_->}, {}, {})
       TerminalDestination.PasswordManager->PasswordManagerRoute()
       TerminalDestination.Skills->com.pocketbotwin.feature.skills.SkillsScreen(
           SkillCatalogState(snapshot=SkillCatalogSnapshot(SkillCatalogSource(ConnectionId("demo"),EndpointIdentity("https://example.invalid"),"demo"),0,listOf(AgentSkill("demo-skill","Research notes","Organize research into clear notes and summaries.","Research")))),
           emptyList(),null,"Demo catalog \u00b7 synthetic",{}, {}, {})
       TerminalDestination.News->Text("News: open the normal app for saved editions")
       TerminalDestination.Workout->Text("Workout library: open the normal app for offline exercises and tracking")
       TerminalDestination.Translate->Text("Translation preview: open the normal app for the local image workspace")
       TerminalDestination.Shopping->Text("Shopping preview: open the normal app for your lists; this demo has no network access")
       TerminalDestination.Calendar->CalendarScreen(stores.calendar)
       TerminalDestination.Lists->ListsScreen(stores.lists)
       TerminalDestination.Meeting->Text("Meeting: open the normal app for live transcription")
       TerminalDestination.Notes->NotesScreen(stores.notes)
       TerminalDestination.Contacts->ContactsScreen(stores.contacts)
       TerminalDestination.Settings->Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        SectionHeader("DEMO SETTINGS","Every sample stays in a separate debug store")
        Button(onClick={dark=!dark}){Text(if(dark)"Use light theme" else "Use dark theme")}
        Text("This preview never calls an AI provider. Use the normal local app for connection, capture and voice setup.")
        OutlinedButton(onClick={startActivity(Intent(this@DemoActivity,MainActivity::class.java));finish()}){Text("Open normal local app")}
       }
      }
     }
    }
   }
  }
 }
}
private class DemoStores private constructor(context:Context) {
 val home=HomeRepository.open(context,true)
 val calendar=RoomCalendarRepository(CalendarDatabase.open(context,true))
 val lists=RoomListsRepository(ListsDatabase.open(context,true))
 val notes=RoomNotesRepository(NotesDatabase.open(context,true))
 val contacts=RoomContactsRepository(ContactsDatabase.open(context,true))
 companion object { private var instance:DemoStores?=null;fun get(context:Context)=instance ?: DemoStores(context.applicationContext).also{instance=it} }
}
