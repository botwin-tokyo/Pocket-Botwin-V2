package com.pocketbotwin.feature.lights

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.contracts.LightsRepository
import com.pocketbotwin.core.designsystem.ClippedPanel
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.launch

internal fun LightRoute.label()=when(this){LightRoute.CLOUD->"Cloud";LightRoute.AUTO->"Auto";LightRoute.BLUETOOTH->"Nearby Bluetooth";LightRoute.LAN->"Local Wi-Fi"}

@Composable internal fun LightConnectionOptions(d:LightDevice,state:LightsState,repo:LightsRepository) {
    val scope=rememberCoroutineScope()
    val local=state.disk.local[d.key]?:LightLocal()
    val linked=state.disk.bindings.any {it.deviceKey==d.key&&it.route==LightRoute.BLUETOOTH}
    var denied by remember {mutableStateOf(false)}
    var linking by remember {mutableStateOf(false)}
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result->
        denied=result.values.any {!it}
        if(!denied)scope.launch {repo.scanNearby()}
    }
    ClippedPanel(Modifier.fillMaxWidth()) {
        Text("CONNECTION",style=MaterialTheme.typography.labelLarge)
        Text(state.message,style=MaterialTheme.typography.bodySmall)
        Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
            listOf(LightRoute.CLOUD,LightRoute.AUTO,LightRoute.BLUETOOTH).forEach {route->
                FilterChip(selected=local.route==route,enabled=route==LightRoute.CLOUD||linked,onClick={scope.launch {repo.local(d.key,local.copy(route=route));repo.refresh(listOf(d.key),true)}},label={Text(route.label())})
            }
        }
        Text(when(local.route){LightRoute.CLOUD->"Works away from home using Wi-Fi or cellular internet.";LightRoute.AUTO->"Uses a ready nearby connection, otherwise cloud. Scenes may need cloud.";else->"Nearby only. Bluetooth must be on; internet is not required. Scenes need Cloud or Auto."},style=MaterialTheme.typography.bodySmall)
        if(d.sku=="H6008") {
            OutlinedButton(enabled=!state.scanning&&!linking,onClick={permission.launch(if(Build.VERSION.SDK_INT>=31)arrayOf(Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT) else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION))}) {Text(if(state.scanning)"Finding nearby lights…" else "Find nearby lights")}
            if(denied)Text("Nearby devices permission needed. Allow it in Android app settings if the prompt no longer appears.")
            if(linking)LinearProgressIndicator(Modifier.fillMaxWidth())
            state.nearby.filter {it.matchedDeviceKey==d.key}.forEach {candidate->
                TextButton(enabled=!linking,onClick={scope.launch {linking=true;try {repo.linkNearby(d.key,candidate.id)} finally {linking=false}}}) {Text(if(linked)"Verify & reconnect nearby" else "Verify & link nearby")}
            }
            if(linked)TextButton(onClick={scope.launch {repo.forgetLocal(d.key)}}){Text("Forget nearby connection")}
        } else Text("Bluetooth is not verified for this model. Its supported cloud controls remain available.",style=MaterialTheme.typography.bodySmall)
        Text("New lights are set up in Govee Home first. Local Wi-Fi control is not enabled in this release.",style=MaterialTheme.typography.bodySmall)
    }
}
