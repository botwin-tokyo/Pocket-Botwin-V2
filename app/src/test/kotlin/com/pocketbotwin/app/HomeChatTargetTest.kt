package com.pocketbotwin.app

import com.pocketbotwin.core.model.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import org.junit.Assert.*
import org.junit.Test

class HomeChatTargetTest {
    private fun profile(id:String,origin:String)=ConnectionProfile(ConnectionId(id),id,ConnectionMode.COMPANION,EndpointIdentity(origin),ModelConfig("companion"))
    @Test fun personalMacUsesExactHostAndKeepsExistingProfile() {
        val mac=profile("mac","https://chat.example")
        val other=profile("other","https://different.example")
        assertEquals(other,resolveHomeChatProfile(HomeChatTarget.CHAT_SERVER,listOf(other,mac),other.id))
    }
    @Test fun disconnectedDotsNeverFallsBackToActiveMac() {
        val mac=profile("mac","https://chat.example")
        assertNull(resolveHomeChatProfile(HomeChatTarget.AGENT_DOTS,listOf(mac),mac.id))
    }
    @Test fun dotsResolvesOnlyExactHostAndProtocol() {
        val dots=profile("dots","https://dots.example").copy(mode=ConnectionMode.DOTS,modelConfig=ModelConfig(DotsGateway.PROTOCOL))
        assertEquals(dots,resolveHomeChatProfile(HomeChatTarget.AGENT_DOTS,listOf(dots),null))
        assertNull(resolveHomeChatProfile(HomeChatTarget.CHAT_SERVER,listOf(dots),dots.id))
    }
    @Test fun ambiguousMacProfilesRequireActiveMatch() {
        val first=profile("one","https://chat.example")
        val second=profile("two","https://chat.example")
        assertNull(resolveHomeChatProfile(HomeChatTarget.CHAT_SERVER,listOf(first,second),null))
        assertEquals(second,resolveHomeChatProfile(HomeChatTarget.CHAT_SERVER,listOf(first,second),second.id))
    }
    @Test fun targetPersistsAndExistingPreferencesDefaultToMac() {
        assertEquals(HomeChatTarget.CHAT_SERVER,Json.decodeFromString<Preferences>("{}").homeChatTarget)
        val preferences=Preferences(homeChatTarget=HomeChatTarget.AGENT_DOTS)
        assertEquals(preferences,Json.decodeFromString<Preferences>(Json.encodeToString(preferences)))
    }
}
