package com.pocketbotwin.feature.health
import android.content.Context
import androidx.room.*
import com.pocketbotwin.core.contracts.BodyCompositionRepository
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString

@Entity(tableName="body_records",primaryKeys=["kind","id"])
data class BodyRow(val kind:String,val id:String,val payload:String)
@Dao interface BodyDao {
    @Query("SELECT * FROM body_records") fun observe():kotlinx.coroutines.flow.Flow<List<BodyRow>>
    @Query("SELECT * FROM body_records") suspend fun all():List<BodyRow>
    @Query("SELECT * FROM body_records WHERE kind=:kind AND id=:id") suspend fun get(kind:String,id:String):BodyRow?
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun put(row:BodyRow)
    @Query("DELETE FROM body_records WHERE kind=:kind AND id=:id") suspend fun delete(kind:String,id:String)
}
@Database(entities=[BodyRow::class],version=1,exportSchema=true)
abstract class BodyCompositionDatabase:RoomDatabase() {
    abstract fun bodyDao():BodyDao
    companion object {fun open(context:Context)=Room.databaseBuilder(context.applicationContext,BodyCompositionDatabase::class.java,"body-composition.db").build()}
}
class BodyCompositionStore(private val db:BodyCompositionDatabase):BodyCompositionRepository {
    val serverExport=com.pocketbotwin.core.contracts.HealthExportSource {consume -> db.withTransaction {
        var offset=0
        while(true) {
            val rows=db.openHelper.readableDatabase.query("SELECT kind,id,payload FROM body_records WHERE kind IN ('measurement','deleted','circumference','profile','goals') ORDER BY kind,id LIMIT 200 OFFSET $offset").use {c->buildList {
                while(c.moveToNext())add(com.pocketbotwin.core.contracts.HealthExportRecord(if(c.getString(0) in setOf("measurement","deleted"))"body" else "body_"+c.getString(0),c.getString(1),c.getString(2),c.getString(0)=="deleted"))
            }}
            if(rows.isEmpty())break
            rows.forEach {consume(it)};offset+=rows.size
        }
    }}
    companion object {fun open(context:Context)=BodyCompositionStore(BodyCompositionDatabase.open(context))}
    fun close()=db.close()
    private val dao=db.bodyDao();private val json=Json {encodeDefaults=true;ignoreUnknownKeys=true}
    private fun decode(rows:List<BodyRow>)=BodyCompositionState(
        rows.filter {it.kind=="profile"}.map {json.decodeFromString<BiometricProfile>(it.payload).also {p->p.validate()}},
        rows.filter {it.kind=="measurement"}.map {json.decodeFromString<BodyMeasurement>(it.payload).also {m->m.validate()}},
        rows.filter {it.kind=="goals"}.map {json.decodeFromString<BodyGoals>(it.payload).also {g->g.validate()}},
        rows.filter {it.kind=="circumference"}.map {json.decodeFromString<Circumference>(it.payload).also {c->c.validate()}},
        rows.firstOrNull {it.kind=="preferences"}?.let {json.decodeFromString<ScalePreferences>(it.payload).also {p->p.validate()}}?:ScalePreferences())
    override fun observe()=dao.observe().map(::decode)
    override suspend fun snapshot()=decode(dao.all())
    override suspend fun preferences(value:ScalePreferences)=db.withTransaction {
        value.validate();val selected=value.selectedProfile;require(selected==null||dao.get("profile",selected)!=null)
        dao.put(BodyRow("preferences","main",json.encodeToString(value)))
    }
    override suspend fun saveProfile(profile:BiometricProfile)=db.withTransaction {
        profile.validate();val previous=dao.get("profile",profile.id)?.let {json.decodeFromString<BiometricProfile>(it.payload)}
        require(profile.revision==(previous?.revision?:0)+1){"Profile changed; reload before saving"}
        dao.put(BodyRow("profile",profile.id,json.encodeToString(profile)))
        val prefs=snapshot().preferences
        if(prefs.selectedProfile==null)preferences(prefs.copy(selectedProfile=profile.id))
    }
    override suspend fun save(measurement:BodyMeasurement):Boolean=db.withTransaction {
        measurement.validate();require(dao.get("profile",measurement.profile.id)!=null)
        require(dao.get("deleted",measurement.id)==null){"Reading was deleted; replay ignored"}
        val old=dao.get("measurement",measurement.id)
        if(old!=null) { val saved=json.decodeFromString<BodyMeasurement>(old.payload)
            require(saved.observation==measurement.observation&&saved.profile==measurement.profile&&saved.values==measurement.values){"Conflicting measurement identity"};false
        } else {dao.put(BodyRow("measurement",measurement.id,json.encodeToString(measurement)));true}
    }
    override suspend fun updateNotes(id:String,notes:String)=db.withTransaction {
        val old=dao.get("measurement",id)?:error("Reading no longer exists")
        val value=json.decodeFromString<BodyMeasurement>(old.payload).let {it.copy(notes=notes,revision=it.revision+1)}.also {it.validate()}
        dao.put(BodyRow("measurement",id,json.encodeToString(value)))
    }
    override suspend fun delete(id:String)=db.withTransaction {dao.delete("measurement",id);dao.put(BodyRow("deleted",id,"{}"))}
    override suspend fun goals(value:BodyGoals) {value.validate();require(dao.get("profile",value.profileId)!=null);dao.put(BodyRow("goals",value.profileId,json.encodeToString(value)))}
    override suspend fun circumference(value:Circumference) {value.validate();require(dao.get("profile",value.profileId)!=null);dao.put(BodyRow("circumference",value.id,json.encodeToString(value)))}
    override suspend fun deleteCircumference(id:String) {dao.delete("circumference",id)}
}
