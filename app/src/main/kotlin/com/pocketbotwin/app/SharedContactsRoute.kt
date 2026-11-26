package com.pocketbotwin.app

import com.pocketbotwin.core.designsystem.PageNumberBadge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketbotwin.feature.contacts.ui.SharedContactsScreen
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable fun SharedContactsRoute(controller:SharedContactsController,schedule:ScheduleController,localOpenToken:String?=null,
    onDial:(String)->Unit,onEmail:(String)->Unit,local:@Composable ()->Unit) {
    val state by controller.state.collectAsStateWithLifecycle()
    var shared by rememberSaveable {mutableStateOf(true)}
    val scope=rememberCoroutineScope()
    LaunchedEffect(localOpenToken) {if(!localOpenToken.isNullOrBlank())shared=false}
    Column(Modifier.fillMaxSize()) {
        FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (shared) PageNumberBadge()
            FilterChip(shared,{shared=true},label={Text("Shared contacts")})
            FilterChip(!shared,{shared=false},label={Text("On this device")})
        }
        if(!shared)Box(Modifier.weight(1f)){local()}
        else if(state.configured)Box(Modifier.weight(1f)){SharedContactsScreen(controller,onDial,onEmail) {frame,name,thumb->ContactPortrait(controller,frame,name,thumb)}}
        else Column(Modifier.padding(16.dp)) {
            Text("Connect shared Contacts using your configured Calendar & To-do connection.")
            Button(enabled=!state.busy && schedule.configuration()!=null,onClick={scope.launch {schedule.configuration()?.let {controller.useScheduleConnection(it)}}}){Text("Connect shared Contacts")}
            if(schedule.configuration()==null)Text("Set up Calendar & To-do first, or have this device provisioned.")
            state.message?.let {Text(it)}
        }
    }
}
