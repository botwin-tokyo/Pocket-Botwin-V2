package com.pocketbotwin.feature.lights

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class RoomLightsRepository(private val store:LightsStore,private val access:LightsAccess,
    private val online:()->Boolean={true},private val now:()->Long=System::currentTimeMillis,private val nearby:LocalLightsAccess=NoLocalLights):LightsRepository {
    private val router=LightRouter(access,nearby,online,now)
    private val mutable=MutableStateFlow(LightsState());override val state=mutable.asStateFlow()
    private val data=Mutex();private val setup=Mutex();private val discovery=Mutex();private val rate=Mutex()
    private val deviceLocks=ConcurrentHashMap<String,Mutex>();private val jobs=ConcurrentHashMap.newKeySet<Job>()
    private val generations=ConcurrentHashMap<String,AtomicLong>();private val lastWrites=ConcurrentHashMap<String,Long>()
    private var lastAccountWrite=0L;private var account:String?=null;private var loaded=false
    private suspend fun ready()=data.withLock {
        if(!loaded) {
            account=access.account()
            try {val disk=(account?.let {store.load(it)}?:LightsDisk()).let {d->d.copy(outcomes=d.outcomes.map {if(it.status=="Sending")it.copy(status="Unknown",message="App restarted after dispatch; refresh before retry") else it})};account?.let {store.save(it,disk)};mutable.value=LightsState(disk=disk,configured=access.cloudConnected(),message=if(account==null)"Connect Govee to discover your lights" else "Saved lights • refresh to check current state")}
            catch(_:Exception){mutable.value=LightsState(configured=access.cloudConnected(),broken=true,message="Lights storage could not be read. Existing data has not been reset.")}
            loaded=true
        }
    }
    private suspend fun change(id:String?,transform:(LightsDisk)->LightsDisk)=data.withLock {
        if(id!=account || state.value.broken)return@withLock
        val next=transform(state.value.disk)
        if(id!=null)store.save(id,next)
        mutable.update {it.copy(disk=next)}
    }
    private fun message(s:String){mutable.update {it.copy(message=s)}}
    private suspend fun failure(id:String?,e:Exception) {
        if(e is CancellationException)throw e
        if(e is LightApiFailure) {
            change(id){it.copy(authBlocked=it.authBlocked || e.code in listOf(401,403),retryAt=if(e.code==429)maxOf(e.retryAt,now()+60_000) else it.retryAt)}
            message(when(e.code){401,403->"Govee key needs attention. Replace it in Connection.";429->"Govee requested a pause. Saved lights remain available.";else->"Govee could not complete the request (${e.code})."})
        }else message(if(e is IllegalArgumentException||e is LightCommandRejected)e.message?:"Check the selected values" else "Could not complete the operation. Saved data is retained.")
    }
    private suspend fun allowed(cloud:Boolean=true):String? {
        ready();val id=account
        when {state.value.broken->return null;id==null->message("Connect Govee first")
            !cloud->return id
            !access.cloudConnected()->message("Cloud is disconnected; linked nearby lights remain available")
            state.value.disk.authBlocked->message("Replace or reconnect your Govee API key")
            now()<state.value.disk.retryAt->message("Waiting for Govee's retry cooldown")
            !online()->message("Offline • showing last known state. Controls require internet.")
            else->return id}
        return null
    }
    override suspend fun configure(key:String) {
        ready();if(!setup.tryLock())return
        leave();mutable.update {it.copy(busy=true)}
        try {
            val (id,devices)=access.connect(key.trim())
            data.withLock {account=id;mutable.value=LightsState(configured=true);val disk=LightsDisk(devices=devices,local=devices.associate {it.key to LightLocal()},discoveredAt=now(),discoveryAttempt=now());store.save(id,disk);mutable.value=LightsState(disk,configured=true,message="Connected • choose lights in Add / Discover")}
        }catch(e:CancellationException){throw e}catch(_:Exception){message("Could not verify or save this key. Check the key and connection, then retry.")}finally{mutable.update {it.copy(busy=false)};setup.unlock()}
    }
    override suspend fun disconnect(){ready();setup.withLock {leave();access.disconnect();val id=access.account();data.withLock {account=id;mutable.value=if(id==null)LightsState(message="Disconnected. No queued light actions will run.") else mutable.value.copy(configured=false,message="Cloud disconnected. Verified nearby bindings are retained; no queued actions will run.")}}}
    override suspend fun discover(manual:Boolean) {
        ready();if(!discovery.tryLock())return
        try {
            val id=allowed()?:return
            val d=state.value.disk;val gap=if(manual)10_000 else 15*60_000
            if(d.discoveryAttempt>0 && now()<d.discoveryAttempt+gap)return
            mutable.update {it.copy(busy=true)};change(id){it.copy(discoveryAttempt=now())}
            val fresh=access.transport(id).discover();val keys=fresh.map {it.key}.toSet()
            change(id){old->old.copy(devices=fresh+old.devices.filter {it.key !in keys},discoveredAt=now(),local=(old.local+fresh.filter {it.key !in old.local}.associate {it.key to LightLocal()}).mapValues {(k,v)->v.copy(missing=k !in keys)})}
            message("Device list refreshed • select new lights in Add / Discover")
        }catch(e:Exception){failure(account,e)}finally{mutable.update {it.copy(busy=false)};discovery.unlock()}
    }
    override suspend fun local(key:String,value:LightLocal) {
        ready();try {require(value.alias.length<=100 && value.room.length<=60);require(state.value.disk.devices.any {it.key==key});if(value.route in listOf(LightRoute.BLUETOOTH,LightRoute.LAN))require(state.value.disk.bindings.any {it.deviceKey==key&&it.route==value.route}){"Link this light locally first"};if(!value.selected||value.route!=state.value.disk.local[key]?.route)generations[key]?.incrementAndGet();change(account){it.copy(local=it.local+(key to value))}}catch(e:Exception){failure(account,e)}
    }
    private suspend fun readLocked(id:String,d:LightDevice,force:Boolean=false,dispatch:LightDispatch=router.select(id,d,state.value.disk)) {
        val attemptKey="${d.key}|${dispatch.route}"
        val attempts=state.value.disk.stateAttempts[attemptKey]?:0
        if(!force && now()<attempts+15_000)return
        change(id){it.copy(stateAttempts=it.stateAttempts+(attemptKey to now()))}
        val observation=dispatch.transport.read(d).copy(source=dispatch.route)
        change(id){it.copy(observations=it.observations+(d.key to observation))}
    }
    override suspend fun refresh(keys:List<String>,manual:Boolean) {
        val id=allowed(false)?:return
        var checked=0;var failed=false
        // Bound each visible-page batch; lazy UI supplies only its current viewport, not the entire home.
        for(key in keys.distinct().take(12)) {
            if(id!=account)break
            if(state.value.disk.local[key]?.selected!=true)continue
            val lock=deviceLocks.getOrPut(key){Mutex()};if(!lock.tryLock())continue
            try {val d=state.value.disk.devices.firstOrNull {it.key==key}?:continue;readLocked(id,d);checked++}catch(e:Exception){failed=true;failure(id,e);if(e is LightApiFailure && e.code in listOf(401,403,429))break}finally{lock.unlock()}
        }
        if(checked>0&&!failed)message("Showing reported state for selected lights")
    }
    private fun deviceWithScenes(key:String):LightDevice {
        val d=state.value.disk.devices.first {it.key==key}
        val extra=state.value.disk.scenes[key]?.capabilities.orEmpty()
        val merged=(d.capabilities+extra).groupBy {it.key}.values.map {list->
            val last=list.last();if(list.size==1)last else last.copy(parameters=buildJsonObject {last.parameters.forEach {put(it.key,it.value)};put("options",JsonArray(list.flatMap {it.options}.distinctBy {it["value"]}))})
        }
        return d.copy(capabilities=merged)
    }
    private suspend fun outcome(id:String,key:String,s:LightSetting,uuid:String,status:String,note:String="",route:LightRoute=LightRoute.CLOUD)=change(id){disk->
        disk.copy(outcomes=(disk.outcomes.filterNot {it.id==uuid}+LightCommandOutcome(uuid,key,s.instance,s.value,status,now(),note,route)).filter {it.at>now()-7*86_400_000L}.takeLast(1000))
    }
    override fun leave(){jobs.toList().forEach {it.cancel()};generations.values.forEach {it.incrementAndGet()};nearby.close()}
    override suspend fun command(keys:List<String>,settings:List<LightSetting>) {
        val id=allowed(false)?:return;val job=currentCoroutineContext()[Job]?:return;jobs.add(job)
        val unique=keys.distinct();val versions=unique.associateWith {generations.getOrPut(it){AtomicLong()}.incrementAndGet()}
        try {
            require(unique.isNotEmpty() && unique.size<=200 && settings.isNotEmpty() && settings.size<=8)
            require(!(settings.any {it.instance=="colorRgb"} && settings.any {it.instance=="colorTemperatureK"})){"Choose color or white temperature, not both"}
            // Validate every target before changing any device.
            unique.forEach {key->require(state.value.disk.local[key]?.selected==true){"Select the light first"};val d=deviceWithScenes(key);settings.forEach {s->LightValues.validate(d.capabilities.firstOrNull {it.type==s.type && it.instance==s.instance}?:throw IllegalArgumentException("One selected light does not support ${s.instance}"),s.value)}}
            val routes=unique.associateWith {key->settings.associateWith {s->router.select(id,deviceWithScenes(key),state.value.disk,s)}}
            for(key in unique) {
                val lock=deviceLocks.getOrPut(key){Mutex()}
                lock.withLock {
                    val d=deviceWithScenes(key)
                    for(s in settings) {
                        if(id!=account || generations[key]?.get()!=versions[key])break
                        val dispatch=routes.getValue(key).getValue(s)
                        if(allowed(dispatch.route==LightRoute.CLOUD)!=id)break
                        val uuid=UUID.randomUUID().toString();var sent=false;var accepted=false
                        try {
                            val previous=state.value.disk.outcomes.lastOrNull {it.deviceKey==key && it.instance==s.instance}
                            if(previous?.status=="Unknown") {
                                readLocked(id,d,true,dispatch)
                                val observed=state.value.disk.observations[key]
                                if(observed?.online==true && observed.value(s.instance)==s.value){outcome(id,key,s,uuid,"Confirmed","Refreshed state already matches; no replay",dispatch.route);continue}
                            }
                            require(state.value.disk.observations[key]?.let {it.source!=dispatch.route||it.online!=false}!=false){"This light is offline on the selected connection; refresh before controlling it"}
                            rate.withLock {
                                val wait=maxOf((lastWrites[key]?:0)+1000,lastAccountWrite+250)-now();if(wait>0)delay(wait)
                                currentCoroutineContext().ensureActive()
                                if(generations[key]?.get()!=versions[key])return@withLock
                                lastWrites[key]=now();lastAccountWrite=now()
                            }
                            if(generations[key]?.get()!=versions[key] || allowed(dispatch.route==LightRoute.CLOUD)!=id)break
                            dispatch.transport.prepare(d)
                            if(generations[key]?.get()!=versions[key] || id!=account)break
                            outcome(id,key,s,uuid,"Sending",route=dispatch.route);mutable.update {it.copy(activeCommands=it.activeCommands+key)}
                            sent=true;dispatch.transport.write(d,s);accepted=true;outcome(id,key,s,uuid,"Accepted","Waiting for reported state",dispatch.route)
                            delay(1200);readLocked(id,d,true,dispatch)
                            var o=state.value.disk.observations[key]
                            if(o?.online==true && o.value(s.instance)!=null && o.value(s.instance)!=s.value){delay(1800);readLocked(id,d,true,dispatch);o=state.value.disk.observations[key]}
                            val confirmed=o?.online==true && o.value(s.instance)==s.value
                            outcome(id,key,s,uuid,if(confirmed)"Confirmed" else "Accepted",if(confirmed)"Reported state matches" else "Not confirmed by device state",dispatch.route)
                        }catch(e:CancellationException){if(sent)withContext(NonCancellable){outcome(id,key,s,uuid,"Unknown","Interrupted after dispatch; refresh before retry",dispatch.route)};throw e}
                        catch(e:Exception){outcome(id,key,s,uuid,if(accepted)"Accepted" else if(sent && e !is LightCommandRejected && (e !is LightApiFailure || e.code>=500 || e.code==408))"Unknown" else "Failed",if(accepted)"State readback unavailable; command was accepted" else "Refresh before retry",dispatch.route);failure(id,e);break}
                        finally {mutable.update {it.copy(activeCommands=it.activeCommands-key)}}
                    }
                }
            }
            message("Action finished • see each light's result")
        }catch(e:Exception){failure(id,e)}finally {jobs.remove(job)}
    }
    override suspend fun group(value:LightGroup?,deleteId:String?) {
        ready();try {value?.let {require(it.name.isNotBlank() && it.name.length<=60 && it.members.isNotEmpty() && it.members.all {key->state.value.disk.devices.any {d->d.key==key}})}
            change(account){it.copy(groups=it.groups.filterNot {g->g.id==(value?.id?:deleteId)}+listOfNotNull(value))}
        }catch(e:Exception){failure(account,e)}
    }
    override suspend fun preset(value:LightPreset?,deleteId:String?) {
        ready();try {value?.let {require(it.name.isNotBlank() && it.name.length<=60 && it.targets.isNotEmpty() && it.targets.size<=200 && it.settings.isNotEmpty() && it.settings.size<=8);require(!(it.settings.any {s->s.instance=="colorRgb"} && it.settings.any {s->s.instance=="colorTemperatureK"}));require(compatibleSettings(it.targets.map {key->deviceWithScenes(key)},it.settings)){"Preset values must be supported by every target"}}
            change(account){it.copy(presets=(it.presets.filterNot {p->p.id==(value?.id?:deleteId)}+listOfNotNull(value)).sortedBy {p->p.order})}
        }catch(e:Exception){failure(account,e)}
    }
    override suspend fun scenes(key:String,manual:Boolean) {
        val id=allowed()?:return;val lock=deviceLocks.getOrPut(key){Mutex()};if(!lock.tryLock())return
        try {
            val d=deviceWithScenes(key);val disk=state.value.disk
            if(now()<(disk.sceneAttempts[key]?:0)+10_000 || !manual && now()<(disk.scenes[key]?.savedAt?:0)+86_400_000)return
            change(id){it.copy(sceneAttempts=it.sceneAttempts+(key to now()))}
            val api=access.transport(id);val capabilities=mutableListOf<LightCapability>()
            if(d.capabilities.any {it.instance=="lightScene"})capabilities+=api.scenes(d)
            if(d.capabilities.any {it.instance=="diyScene"})capabilities+=api.scenes(d,true)
            change(id){it.copy(scenes=it.scenes+(key to LightSceneCache(capabilities,now(),it.scenes[key]?.favorites.orEmpty())))}
        }catch(e:Exception){failure(id,e)}finally{lock.unlock()}
    }
    override suspend fun sceneFavorite(key:String,value:String,favorite:Boolean){ready();try {change(account){val c=it.scenes[key]?:LightSceneCache();it.copy(scenes=it.scenes+(key to c.copy(favorites=if(favorite)c.favorites+value else c.favorites-value)))}}catch(e:Exception){failure(account,e)}}
    override suspend fun scanNearby() {
        val id=allowed(false)?:return;if(!setup.tryLock())return
        val job=currentCoroutineContext()[Job]?:run {setup.unlock();return};jobs.add(job)
        mutable.update {it.copy(scanning=true,nearby=emptyList())}
        try {
            val found=nearby.scan(state.value.disk.devices.filter {state.value.disk.local[it.key]?.selected==true})
            if(id==account)mutable.update {it.copy(nearby=found,message=if(found.isEmpty())"No matching nearby lights found. Keep the light powered and try again nearby." else "Nearby candidates found. Link verifies the full device identity before enabling control.")}
        }catch(e:Exception){failure(id,e)}finally {mutable.update {it.copy(scanning=false)};jobs.remove(job);setup.unlock()}
    }
    override suspend fun linkNearby(key:String,candidateId:String) {
        val id=allowed(false)?:return;val job=currentCoroutineContext()[Job]?:return;jobs.add(job)
        try {deviceLocks.getOrPut(key){Mutex()}.withLock {
            val device=state.value.disk.devices.first {it.key==key}
            val candidate=state.value.nearby.first {it.id==candidateId}
            require(candidate.matchedDeviceKey==key&&state.value.disk.local[key]?.selected==true){"Select the matching owned light first"}
            val binding=nearby.link(device,candidate)
            require(binding.deviceKey==key&&binding.route in listOf(LightRoute.BLUETOOTH,LightRoute.LAN))
            change(id){it.copy(bindings=it.bindings.filterNot {b->b.deviceKey==key&&b.route==binding.route}+binding,local=it.local+(key to (it.local[key]?:LightLocal()).copy(route=LightRoute.AUTO)))}
            readLocked(id,device,true,LightDispatch(binding.route,nearby.transport(binding)))
            message("Nearby identity verified. Auto uses ready local connections and cloud when away.")
        }}catch(e:Exception){failure(id,e)}finally{jobs.remove(job)}
    }
    override suspend fun forgetLocal(key:String) {
        ready();try {generations[key]?.incrementAndGet();change(account){it.copy(bindings=it.bindings.filterNot {b->b.deviceKey==key},local=it.local+(key to (it.local[key]?:LightLocal()).copy(route=LightRoute.CLOUD)))};message("Local link forgotten. Cloud settings are retained.")}
        catch(e:Exception){failure(account,e)}
    }
}
