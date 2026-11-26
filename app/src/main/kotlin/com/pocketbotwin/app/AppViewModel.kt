package com.pocketbotwin.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class AppViewModel(application:Application):AndroidViewModel(application) {
    val root=(application as PocketApplication).root
    val error=MutableStateFlow<String?>(null)
    val assistant=root.settings.observeAssistant().catch { if(it is CancellationException) throw it;error.value="Assistant settings could not be loaded. Existing files were preserved." }.stateIn(viewModelScope,SharingStarted.Eagerly,AssistantProfile())
    val preferences=root.settings.observePreferences().catch { if(it is CancellationException) throw it;error.value="Appearance settings could not be loaded." }.stateIn(viewModelScope,SharingStarted.Eagerly,Preferences())
    val onboarded=root.settings.observeOnboarded().catch { if(it is CancellationException) throw it;error.value="Onboarding settings could not be loaded." }.stateIn(viewModelScope,SharingStarted.Eagerly,true)
    val connections=root.settings.observeConnections().catch { if(it is CancellationException)throw it;error.value="Connection settings are unavailable" }.stateIn(viewModelScope,SharingStarted.Eagerly,emptyList())
    val activeConnection=root.settings.observeActiveConnection().catch { if(it is CancellationException)throw it }.stateIn(viewModelScope,SharingStarted.Eagerly,null)
    fun selectConnection(id:ConnectionId?)=viewModelScope.launch { try { root.settings.selectConnection(id) } catch(e:CancellationException){throw e} catch(_:Exception){error.value="The selection could not be saved. Retry when local storage is available."} }
    fun saveName(name:String,finishSetup:Boolean=false)=viewModelScope.launch {
        try { when(val result=root.settings.saveAssistant(assistant.value.copy(displayName=name),assistant.value.revision)) {
            is WriteResult.Saved -> { error.value=null;if(finishSetup)root.settings.finishOnboarding() }
            is WriteResult.Rejected -> error.value=result.issues.joinToString { it.message }
            is WriteResult.Conflict -> error.value="Name changed elsewhere. Review the current name before saving again."
            else -> error.value="Name could not be saved. Your entered text is still available."
        } } catch(e:CancellationException){throw e} catch(_:Exception){error.value="Setup could not be saved. Your name is still in the editor; retry."}
    }
    override fun onCleared(){root.closeSpeech();super.onCleared()}
    fun savePreferences(value:Preferences)=viewModelScope.launch { error.value=if(root.settings.savePreferences(value) is WriteResult.Saved) null else "Preferences could not be saved; retry when storage is available." }
}
