package com.pocketbotwin.app

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.model.*

class ServiceAddresses(context:Context) {
    private val prefs = context.getSharedPreferences("service_addresses", Context.MODE_PRIVATE)
    fun read(key:String):String = prefs.getString(key,"").orEmpty()
    fun translationApi(secrets:SecretStore) = LocalTranslationApi(secrets,read("ocr"),read("translation"),
        ocrRef=read("ocr_ref"),translationRef=read("translation_ref"))

    fun save(news:String, ocr:String, translation:String) {
        val editor = prefs.edit()
        for ((key, raw) in mapOf("news" to news, "ocr" to ocr, "translation" to translation)) {
            val value = raw.trim()
            if (value.isEmpty()) editor.remove(key)
            else {
                val endpoint = requireNotNull(EndpointPolicy.validate(value).valueOrNull()) { "Enter a valid HTTPS URL for $key." }
                val baseUrl = endpoint.origin + endpoint.pathScope.trimEnd('/')
                editor.putString(key,baseUrl)
                if (key != "news" && (read(key) != baseUrl || read(key+"_ref").isBlank())) {
                    editor.putString(key+"_ref",java.util.UUID.randomUUID().toString())
                }
            }
        }
        check(editor.commit()) { "Could not save service addresses." }
    }
}

@Composable internal fun ServiceAddressScreen(root:AppCompositionRoot, back:()->Unit) {
    val fields = remember { mutableStateMapOf<String,String>().apply {
        for (key in listOf("news","ocr","translation")) put(key,root.services.read(key))
    } }
    var error by remember { mutableStateOf("") }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text("Service addresses",style=MaterialTheme.typography.titleLarge)
        Text("Leave optional services blank to keep them disconnected. Enter model API keys in Translate.")
        for ((key,label) in listOf("news" to "News","ocr" to "OCR","translation" to "Translation")) {
            OutlinedTextField(fields.getValue(key),{fields[key]=it},label={ Text("$label HTTPS URL") },singleLine=true)
        }
        if (error.isNotEmpty()) Text(error,color=MaterialTheme.colorScheme.error)
        Button(onClick={
            runCatching { root.updateServices(fields.getValue("news"),fields.getValue("ocr"),fields.getValue("translation")) }
                .onSuccess { back() }.onFailure { error=it.message.orEmpty() }
        }) { Text("Save") }
        TextButton(onClick=back) { Text("Back") }
    }
}
