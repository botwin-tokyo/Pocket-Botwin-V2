package com.pocketbotwin.core.contracts
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.Flow
interface BodyCompositionRepository {
    fun observe():Flow<BodyCompositionState>
    suspend fun snapshot():BodyCompositionState
    suspend fun saveProfile(profile:BiometricProfile)
    suspend fun preferences(value:ScalePreferences)
    suspend fun save(measurement:BodyMeasurement):Boolean
    suspend fun updateNotes(id:String,notes:String)
    suspend fun delete(id:String)
    suspend fun goals(value:BodyGoals)
    suspend fun circumference(value:Circumference)
    suspend fun deleteCircumference(id:String)
}
interface BodyCompositionCalculator { val version:String; fun calculate(raw:ScaleObservation,profile:BiometricProfile):BodyMeasurement }
