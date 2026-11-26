package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable
import java.time.*

@Serializable enum class BodyMetric(val label:String,val unit:String) {
    WEIGHT("Weight","kg"), BMI("BMI",""), BODY_FAT("Body fat","%"), FAT_FREE_MASS("Fat-free mass","kg"),
    SUBCUTANEOUS_FAT("Subcutaneous fat","%"), VISCERAL_FAT("Visceral fat","index"), WATER("Body water","%"),
    SKELETAL_MUSCLE("Skeletal muscle","%"), MUSCLE_MASS("Muscle mass","kg"), BONE_MASS("Bone mass","kg"),
    PROTEIN("Protein","%"), BMR("Resting energy","kcal/day"), METABOLIC_AGE("Metabolic age","years"), FAT_MASS("Fat mass","kg")
}
@Serializable enum class BodySource { DIRECT_SCALE, MANUAL, IMPORTED }
@Serializable data class BiometricProfile(val id:String,val revision:Int=1,val name:String,
    val heightCm:Double,val birthDate:String,val sex:String,val athlete:Boolean=false,val updatedAt:Long) {
    fun validate() { require(id.length in 1..100&&revision>0&&name.isNotBlank()&&name.length<=80)
        require(heightCm.isFinite()&&heightCm in 50.0..250.0);require(sex in setOf("female","male"))
        require(updatedAt>0);require(!LocalDate.parse(birthDate).isAfter(Instant.ofEpochMilli(updatedAt).atZone(ZoneOffset.UTC).toLocalDate())) }
    fun age(at:Long,zone:ZoneId)=Period.between(LocalDate.parse(birthDate),Instant.ofEpochMilli(at).atZone(zone).toLocalDate()).years
}
@Serializable data class BodyValue(val value:Double,val algorithm:String,val estimated:Boolean=true,val qualification:String="") {
    fun validate(){require(value.isFinite()&&value>=0&&algorithm.length in 1..160&&qualification.length<=1000)}
}
@Serializable data class ScaleObservation(val id:String,val device:String,val model:String,val at:Long,val receivedAt:Long,
    val zone:String,val weightKg:Double,val stable:Boolean,val impedance:Map<String,Double> = emptyMap(),
    val rawHex:List<String> = emptyList(),val decoder:String,val source:BodySource=BodySource.DIRECT_SCALE) {
    fun validate(){require(id.length in 1..200&&device.length in 1..200&&model.length<=100&&at>0&&receivedAt>0)
        ZoneId.of(zone);require(weightKg.isFinite()&&weightKg in 0.1..500.0&&decoder.length in 1..160)
        require(impedance.size<=20&&impedance.all {it.key.length in 1..80&&it.value.isFinite()&&it.value>=0})
        require(rawHex.size<=256&&rawHex.all {it.length<=1024&&it.length%2==0&&it.all {c->c in "0123456789abcdef"}})}
}
@Serializable data class BodyMeasurement(val observation:ScaleObservation,val profile:BiometricProfile,
    val values:Map<BodyMetric,BodyValue>,val status:String,val notes:String="",val revision:Int=1) {
    val id:String get()=observation.id
    fun validate(){observation.validate();profile.validate();require(observation.stable)
        require(values.size<=BodyMetric.entries.size&&values.isNotEmpty());values.values.forEach {it.validate()}
        require(values[BodyMetric.WEIGHT]?.value==observation.weightKg)
        values.filterKeys {it.unit=="%"}.values.forEach {require(it.value<=100)}
        require(status.length in 1..1000&&notes.length<=4000&&revision>0)}
}
@Serializable data class BodyGoals(val profileId:String,val weightKg:Double?=null,val fatPercent:Double?=null,val at:Long) {
    fun validate(){require(profileId.isNotBlank()&&at>0);require(weightKg==null||weightKg.isFinite()&&weightKg in 1.0..500.0);require(fatPercent==null||fatPercent.isFinite()&&fatPercent in 0.1..99.9)}
}
@Serializable data class Circumference(val id:String,val profileId:String,val at:Long,val zone:String,val site:String,val cm:Double,val notes:String="") {
    fun validate(){require(id.length in 1..100&&profileId.isNotBlank()&&at>0);ZoneId.of(zone);require(site in setOf("waist","hip","chest","arm","thigh"));require(cm.isFinite()&&cm in 1.0..300.0&&notes.length<=2000)}
}
@Serializable data class ScalePreferences(val selectedProfile:String?=null,val address:String?=null,val pounds:Boolean=true,
    val reminderTime:String?=null,val autoConnect:Boolean=false) {
    fun validate(){require(selectedProfile==null||selectedProfile.length in 1..100);require(address==null||address.matches(Regex("[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}")));reminderTime?.let(LocalTime::parse)}
}
data class BodyCompositionState(val profiles:List<BiometricProfile> = emptyList(),val measurements:List<BodyMeasurement> = emptyList(),
    val goals:List<BodyGoals> = emptyList(),val circumferences:List<Circumference> = emptyList(),val preferences:ScalePreferences=ScalePreferences()) {
    val profile:BiometricProfile? get()=profiles.firstOrNull {it.id==preferences.selectedProfile}
    val selectedMeasurements get()=measurements.filter {it.profile.id==preferences.selectedProfile}.sortedByDescending {it.observation.at}
}

/** Deliberately limited: a standard BMI calculation is not the vendor body-composition algorithm. */
fun basicBodyMeasurement(observation:ScaleObservation,profile:BiometricProfile):BodyMeasurement {
    observation.validate();profile.validate();require(observation.stable)
    val values=linkedMapOf(BodyMetric.WEIGHT to BodyValue(observation.weightKg,"reported-weight-v1",false),
        BodyMetric.BMI to BodyValue(observation.weightKg/(profile.heightCm/100.0).let {it*it},"standard-bmi-v1",true,"Calculated from measured weight and profile height"))
    return BodyMeasurement(observation,profile,values,"Weight and BMI saved. Body composition awaits a validated scale calculator.").also {it.validate()}
}
/** One last eligible observation per local day; repeated same-day weigh-ins do not dominate averages. */
fun bodyDailyValues(rows:List<BodyMeasurement>,metric:BodyMetric,zone:ZoneId):List<Pair<LocalDate,Double>> = rows
    .groupBy {Instant.ofEpochMilli(it.observation.at).atZone(zone).toLocalDate()}.mapNotNull {(date,day)->
        day.filter {it.values[metric]!=null}.maxByOrNull {it.observation.at}?.values?.get(metric)?.let {date to it.value}
    }.sortedBy {it.first}
fun bodyWeeklyMean(rows:List<BodyMeasurement>,metric:BodyMetric,date:LocalDate,zone:ZoneId):Pair<Double,Int>? {
    val values=bodyDailyValues(rows,metric,zone).filter {it.first>=date.minusDays(6)&&it.first<=date}.map {it.second}
    return values.takeIf {it.isNotEmpty()}?.let {it.average() to it.size}
}
fun bodyDisplayValue(metric:BodyMetric,value:Double,pounds:Boolean)=if(metric.unit=="kg"&&pounds)value*2.20462262185 else value
fun bodyDisplayUnit(metric:BodyMetric,pounds:Boolean)=if(metric.unit=="kg"&&pounds)"lb" else metric.unit
