package com.pocketbotwin.feature.lights

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*

internal class FixtureLights:LightsAccess,LightTransport {
    var identity:String?="account-a";var clock=1_800_000_000_000L;var discoveries=0;var reads=0
    val brightness=LightCapability("devices.capabilities.range","brightness",Json.parseToJsonElement("""{"dataType":"INTEGER","range":{"min":0,"max":100}}""").jsonObject)
    var devices=listOf(LightDevice("one","future-one","Kitchen fixture",capabilities=listOf(brightness)),LightDevice("two","future-two","Other fixture",capabilities=listOf(brightness)))
    val writes=mutableListOf<Pair<String,Int>>();val values=mutableMapOf<String,Int>();var offline:Set<String> = emptySet();var writeFailure:Exception?=null;var discoverFailure:Exception?=null;var blockWrite:CompletableDeferred<Unit>?=null
    override fun account()=identity
    override suspend fun connect(key:String):Pair<String,List<LightDevice>> {identity=key;return key to devices}
    override suspend fun disconnect(){identity=null}
    override fun transport(account:String):LightTransport {check(account==identity);return this}
    override suspend fun discover():List<LightDevice>{discoveries++;discoverFailure?.let {throw it};return devices}
    override suspend fun read(device:LightDevice):LightObservation {reads++;return LightObservation(mapOf(brightness.key to JsonPrimitive(values[device.key]?:10)),clock,device.key !in offline)}
    override suspend fun write(device:LightDevice,setting:LightSetting) {writes+=device.key to setting.value.jsonPrimitive.int;blockWrite?.await();writeFailure?.let {throw it};values[device.key]=setting.value.jsonPrimitive.int}
    override suspend fun scenes(device:LightDevice,diy:Boolean)=emptyList<LightCapability>()
    fun setting(n:Int)=listOf(LightSetting(brightness.type,brightness.instance,JsonPrimitive(n)))
}

class LightsRepositoryTest {
    private lateinit var db:LightsDatabase;private lateinit var store:LightsStore;private lateinit var access:FixtureLights;private lateinit var repo:RoomLightsRepository
    @Before fun prepare()=runBlocking {
        db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(),LightsDatabase::class.java).build();store=LightsStore(db);access=FixtureLights()
        repo=RoomLightsRepository(store,access,now={access.clock});repo.discover()
        access.devices.forEach {repo.local(it.key,LightLocal(selected=true))}
    }
    @After fun close(){db.close()}
    @Test fun rediscoveryPreservesConfigurationAndAccountIsolation()=runBlocking {
        val key=access.devices[0].key;repo.local(key,LightLocal(true,"Desk","Study",true,3))
        repo.group(LightGroup("g","Study",listOf(key)));repo.preset(LightPreset("p","Read",listOf(key),access.setting(40)))
        val fresh=LightDevice("new","never-seen-sku","New light",capabilities=listOf(access.brightness))
        access.devices=listOf(fresh);access.clock+=20_000;repo.discover(true)
        assertTrue(repo.state.value.disk.local[key]!!.missing);assertEquals("Desk",repo.state.value.disk.local[key]!!.alias)
        assertFalse(repo.state.value.disk.local[fresh.key]!!.selected)
        val restarted=RoomLightsRepository(store,access,online={false},now={access.clock});restarted.discover()
        assertEquals("Read",restarted.state.value.disk.presets.single().name);assertEquals("Study",restarted.state.value.disk.groups.single().name)
        restarted.configure("account-b");assertTrue(restarted.state.value.disk.groups.isEmpty());assertTrue(restarted.state.value.disk.presets.isEmpty())
        assertEquals("Read",store.load("account-a").presets.single().name)
    }
    @Test fun offlineMemberDoesNotBlockOtherMembers()=runBlocking {
        val a=access.devices[0].key;val b=access.devices[1].key;access.offline=setOf(a);repo.refresh(listOf(a,b))
        repo.command(listOf(a,b),access.setting(45))
        assertEquals(listOf(b to 45),access.writes)
        assertEquals("Failed",repo.state.value.disk.outcomes.first {it.deviceKey==a}.status)
        assertEquals("Confirmed",repo.state.value.disk.outcomes.last {it.deviceKey==b}.status)
    }
    @Test fun ambiguousWriteIsReadBeforeExplicitRetryAndNotReplayedOnRestart()=runBlocking {
        val key=access.devices[0].key;access.writeFailure=java.io.IOException("timeout")
        repo.command(listOf(key),access.setting(65));assertEquals("Unknown",repo.state.value.disk.outcomes.last().status)
        access.values[key]=65;access.writeFailure=null
        val next=RoomLightsRepository(store,access,now={access.clock});next.discover()
        assertEquals(1,access.writes.size)
        next.command(listOf(key),access.setting(65));assertEquals(1,access.writes.size);assertTrue(access.reads>0)
        assertEquals("Confirmed",next.state.value.disk.outcomes.last().status)
    }
    @Test fun cancelledDispatchRemainsUnknownAndCancelsQueuedIntent()=runBlocking {
        val key=access.devices[0].key;access.blockWrite=CompletableDeferred()
        val dispatched=launch {repo.command(listOf(key),access.setting(60))}
        withTimeout(3000){while(access.writes.isEmpty())delay(10)}
        val queued=launch {repo.command(listOf(key),access.setting(80))};delay(100);repo.leave();dispatched.join();queued.join()
        assertEquals(listOf(key to 60),access.writes);assertEquals("Unknown",repo.state.value.disk.outcomes.last().status)
    }
    @Test fun rateLimitCooldownAndAuthorizationSurviveRestart()=runBlocking {
        access.clock+=20_000;access.discoverFailure=LightApiFailure(429,access.clock+120_000);repo.discover(true)
        val requests=access.discoveries;val next=RoomLightsRepository(store,access,now={access.clock});next.discover(true)
        assertEquals(requests,access.discoveries);assertEquals(access.clock+120_000,next.state.value.disk.retryAt)
        access.clock+=121_000;access.discoverFailure=LightApiFailure(401);next.discover(true)
        assertTrue(next.state.value.disk.authBlocked);val count=access.discoveries;next.discover(true);assertEquals(count,access.discoveries)
    }
    @Test fun invalidGroupSettingsChangeNoDevice()=runBlocking {
        repo.command(access.devices.map {it.key},access.setting(101));assertTrue(access.writes.isEmpty())
    }
    @Test fun newestIntentSupersedesAnOlderUnsentChange()=runBlocking {
        val key=access.devices[0].key;val gate=CompletableDeferred<Unit>();access.blockWrite=gate
        val first=launch {repo.command(listOf(key),access.setting(60))}
        withTimeout(3000){while(access.writes.isEmpty())delay(10)}
        val superseded=launch {repo.command(listOf(key),access.setting(45))};delay(50)
        val latest=launch {repo.command(listOf(key),access.setting(80))};delay(50);gate.complete(Unit)
        joinAll(first,superseded,latest)
        assertEquals(listOf(key to 60,key to 80),access.writes)
        assertEquals(80,repo.state.value.disk.observations[key]!!.number("brightness"))
    }
    @Test fun interruptedRecordsNormalizeAndLargeSnapshotsRoundTrip()=runBlocking {
        val key=access.devices[0].key
        val disk=store.load("account-a").copy(outcomes=listOf(LightCommandOutcome("old",key,"brightness",JsonPrimitive(55),"Sending",access.clock)),scenes=mapOf(key to LightSceneCache(favorites=setOf("x".repeat(250_000)))))
        store.save("account-a",disk)
        val next=RoomLightsRepository(store,access,online={false},now={access.clock});next.discover()
        assertEquals("Unknown",next.state.value.disk.outcomes.single().status)
        assertEquals(250_000,next.state.value.disk.scenes[key]!!.favorites.single().length)
        assertTrue(access.writes.isEmpty())
    }
    @Test fun verifiedLocalRouteWorksOfflineDespiteCloudAuthAndCooldown()=runBlocking {
        val key=access.devices[0].key;val radio=FixtureLights();val binding=LightBinding(key,LightRoute.BLUETOOTH,"synthetic","verified-test",access.clock,listOf(access.brightness))
        val old=store.load("account-a");store.save("account-a",old.copy(bindings=listOf(binding),local=old.local+(key to LightLocal(selected=true,route=LightRoute.BLUETOOTH)),authBlocked=true,retryAt=access.clock+500_000))
        val local=object:LocalLightsAccess {
            override fun availability(binding:LightBinding)=LightLinkState(true,true)
            override suspend fun scan(devices:List<LightDevice>)=emptyList<NearbyLight>()
            override suspend fun link(device:LightDevice,candidate:NearbyLight)=binding
            override fun transport(binding:LightBinding)=radio
            override fun close()=Unit
        }
        val next=RoomLightsRepository(store,access,online={false},now={access.clock},nearby=local)
        next.command(listOf(key),access.setting(42))
        assertTrue(access.writes.isEmpty());assertEquals(listOf(key to 42),radio.writes)
        assertEquals("Confirmed",next.state.value.disk.outcomes.last().status)
        assertEquals(LightRoute.BLUETOOTH,next.state.value.disk.observations[key]!!.source)
        radio.writeFailure=java.io.IOException("ambiguous local timeout")
        next.command(listOf(key),access.setting(43))
        assertEquals("Unknown",next.state.value.disk.outcomes.last().status);assertTrue(access.writes.isEmpty())
    }
}
