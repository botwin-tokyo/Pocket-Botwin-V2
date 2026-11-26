package com.pocketbotwin.app

import android.content.Context
import com.pocketbotwin.adapter.govee.GoveeClient
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

class GoveeAccess(context:Context,private val secrets:SecretStore):LightsAccess {
    private val prefs=context.applicationContext.getSharedPreferences("govee_connection",0)
    private val lock=Mutex()
    private fun ref(id:String)=SecretRef("govee-$id")
    private fun binding(id:String)=CredentialBinding(ref(id),GoveeClient.PROTOCOL,requireNotNull(EndpointPolicy.validate(GoveeClient.ORIGIN).valueOrNull()))
    override fun account()=prefs.getString("account",null)?:prefs.getString("local_scope",null)
    override fun cloudConnected()=prefs.getString("account",null)!=null
    override fun transport(account:String):LightTransport=GoveeClient({
        check(cloudConnected()&&account==account()){"Connection changed"}
        when(val result=secrets.read(binding(account))){is Outcome.Success->result.value;else->throw LightApiFailure(401)}
    })
    override suspend fun connect(key:String):Pair<String,List<LightDevice>> = lock.withLock {
        require(key.length in 10..8192 && key.all {it.code in 33..126}){"Enter a valid API key"}
        val client=GoveeClient({SecretMaterial(key.toByteArray())})
        val devices=client.discover() // Read-only verification before replacing a working connection.
        val id=UUID.randomUUID().toString();val old=account()
        check(SecretMaterial(key.toByteArray()).use {secrets.store(binding(id),it)} is Outcome.Success){"Could not securely store key"}
        if(!prefs.edit().putString("account",id).putString("local_scope",id).commit()){secrets.delete(ref(id));error("Could not save connection")}
        if(old!=null)secrets.delete(ref(old))
        id to devices
    }
    override suspend fun disconnect()=lock.withLock {
        val old=account();check(prefs.edit().putString("local_scope",old).remove("account").commit())
        if(old!=null)secrets.delete(ref(old));Unit
    }
}
