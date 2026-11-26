package com.pocketbotwin.core.model
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable data class BodyCompositionArchive(val schema:Int=1,val exportedAt:Long,
    val profiles:List<BiometricProfile>,val readings:List<BodyMeasurement>,val goals:List<BodyGoals>,val circumferences:List<Circumference>)
object BodyArchive {
    private val json=Json {encodeDefaults=true;prettyPrint=true}
    fun snapshot(state:BodyCompositionState,at:Long,includeNotes:Boolean=false):BodyCompositionArchive {
        val id=state.preferences.selectedProfile
        return BodyCompositionArchive(exportedAt=at,profiles=state.profiles.filter {it.id==id},
            readings=state.selectedMeasurements.map {it.copy(observation=it.observation.copy(rawHex=emptyList()),notes=if(includeNotes)it.notes else "")},
            goals=state.goals.filter {it.profileId==id},circumferences=state.circumferences.filter {it.profileId==id}.map {it.copy(notes=if(includeNotes)it.notes else "")})
    }
    fun json(value:BodyCompositionArchive)=json.encodeToString(value)
    private fun cell(s:Any?):String {val raw=s?.toString().orEmpty();val safe=if(raw.firstOrNull() in listOf('=','+','-','@','\t','\r'))"'"+raw else raw;return "\""+safe.replace("\"","\"\"")+"\""}
    fun csv(value:BodyCompositionArchive):String=buildString {
        append("type,id,profile,measured_at,zone,source,device,metric,value,unit,estimated,algorithm,notes\n")
        value.readings.forEach {r->r.values.forEach {(m,v)->append(listOf("reading",r.id,r.profile.name,r.observation.at,r.observation.zone,r.observation.source,r.observation.device,m.name,v.value,m.unit,v.estimated,v.algorithm,r.notes).joinToString(",",transform=::cell));append('\n')}}
        value.circumferences.forEach {c->append(listOf("circumference",c.id,c.profileId,c.at,c.zone,"MANUAL","",c.site,c.cm,"cm",false,"manual-tape-v1",c.notes).joinToString(",",transform=::cell));append('\n')}
    }
}
