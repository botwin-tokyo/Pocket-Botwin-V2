package com.pocketbotwin.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun LauncherIconSettings(onBack:()->Unit) {
    val context=LocalContext.current
    val icons=remember(context){LauncherIcons(context)}
    var selected by remember {mutableIntStateOf(icons.selected())}
    var notice by remember {mutableStateOf("")}
    val images=listOf(R.drawable.launcher_art_1,R.drawable.launcher_art_2,R.drawable.launcher_art_3,
        R.drawable.launcher_art_4,R.drawable.launcher_art_5,R.drawable.launcher_art_6)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        TextButton(onClick=onBack){Text("Back to Settings")}
        Text("HOME-SCREEN ICON",style=MaterialTheme.typography.headlineMedium)
        Text("Choose your Pocket Botwin icon. Your launcher may take a moment to refresh; its shape may differ from these previews.")
        images.chunked(2).forEachIndexed {row,choices ->
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                choices.forEachIndexed {column,image ->
                    val number=row*2+column+1
                    Card(Modifier.weight(1f).selectable(selected==number,role=Role.RadioButton,onClick={
                        try {icons.select(number);selected=icons.selected();notice="Icon $selected selected."}
                        catch(e:Exception){selected=icons.selected();notice="Could not change icon: ${e.message}"}
                    })) {
                        Image(painterResource(image),contentDescription="Icon $number preview",modifier=Modifier.fillMaxWidth().aspectRatio(1f).padding(8.dp))
                        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                            RadioButton(selected==number,onClick=null)
                            Text("Icon $number"+(if(selected==number) " · Selected" else ""))
                        }
                    }
                }
            }
        }
        if(notice.isNotEmpty())Text(notice)
    }
}
