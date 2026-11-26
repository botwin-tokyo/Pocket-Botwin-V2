package com.pocketbotwin.core.model

import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.security.MessageDigest

/** MIR export grammar established from S1.e.d; records are session-level, not every maneuver. */
object MirCsv {
    fun parse(text:String,zone:ZoneId):BreathImport {
        require(text.length<=20_000_000){"Import exceeds 20 MB"}
        val rows=rows(text.removePrefix("\uFEFF"));require(rows.size in 2..10001){"No data rows or too many sessions"}
        val headers=rows.first().map {it.trim()};require(headers.distinct().size==headers.size){"Duplicate columns"}
        require("SESSION_DATE" in headers&&"FVC_M" in headers){"Not a supported MIR spirometry CSV"}
        val warnings=mutableListOf<String>();val sessions=mutableListOf<BreathSession>()
        rows.drop(1).filter {r->r.any {it.isNotBlank()}}.forEachIndexed {index,row->
            try {
                require(row.size==headers.size){"Column count does not match"}
                val fields=headers.zip(row).toMap();fun field(name:String)=fields[name]?.trim().orEmpty()
                val date=LocalDateTime.parse(field("SESSION_DATE"),DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm:ss").withResolverStyle(ResolverStyle.STRICT))
                require(zone.rules.getValidOffsets(date).size==1){"Ambiguous or nonexistent local timestamp; choose an unambiguous source timezone"}
                val at=date.atZone(zone).toInstant().toEpochMilli();val metrics=linkedMapOf<String,Double>()
                mapOf("FVC_M" to "fvc","FEV1_M" to "fev1","PEF_L/M" to "pef","FEV6_M" to "fev6","FEF2575_M" to "fef2575").forEach {(column,key)->number(field(column))?.let {require(it>=0);metrics[key]=it}}
                if((metrics["fvc"]?:0.0)>0&&metrics["fev1"]!=null)metrics["fev1_fvc"]=100*metrics.getValue("fev1")/metrics.getValue("fvc")
                headers.filter {it.endsWith("_PRED")||it.endsWith("_PERCPRED")||it.endsWith("_ZSCORE")}.forEach {key->number(field(key))?.let {metrics["mir_"+key.lowercase()]=it}}
                val fv=points(field("FVC_Flow_Volume_Points"));val vt=points(field("FVC_Volume_Time_Points"))
                val fingerprint=digest(row.joinToString("\u001f").trim()+"|"+zone.id)
                val trial=BreathTrial("mir:$fingerprint",at,metrics,fv,vt,"MIR reported: FVC ${field("FVC GRADE").ifBlank {"unknown"}}, FEV1 ${field("FEV1 GRADE").ifBlank {"unknown"}}",warnings=listOf("MIR session export: selected curves may not represent every trial", "Ratio derived from exported session values"))
                sessions+=BreathSession("mir:$fingerprint",at,zone.id,"MIR imported test","MIR_CSV",trials=listOf(trial),fingerprint=fingerprint)
            }catch(e:Exception){warnings+="Row ${index+2}: ${e.message ?: "Invalid data"}"}
        }
        return BreathImport(sessions,warnings)
    }
    private fun number(s:String):Double? {
        if(s.isBlank()||s in listOf("-","N/A","null"))return null
        require(!(s.contains(',')&&s.contains('.'))){"Ambiguous numeric format"}
        return s.replace(',','.').toDouble().also {require(it.isFinite())}
    }
    fun points(s:String):List<BreathPoint> {
        if(s.isBlank())return emptyList()
        val pattern=Regex("\\(\\s*([-+0-9.eE]+)\\s*,\\s*([-+0-9.eE]+)\\s*\\)")
        val matches=pattern.findAll(s).toList();require(matches.size<=100000)
        require(pattern.replace(s,"").all {it.isWhitespace()||it=='|'}){"Invalid curve points"}
        return matches.map {BreathPoint(it.groupValues[1].toDouble(),it.groupValues[2].toDouble()).also {p->require(p.x.isFinite()&&p.y.isFinite())}}
    }
    private fun digest(s:String)=MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString(""){"%02x".format(it)}
    private fun rows(s:String):List<List<String>> {
        val result=mutableListOf<List<String>>();var row=mutableListOf<String>();val cell=StringBuilder();var quote=false;var i=0
        while(i<s.length){val c=s[i++];when {
            c=='"' -> if(quote&&i<s.length&&s[i]=='"'){cell.append('"');i++}else quote=!quote
            c==';'&&!quote -> {row.add(cell.toString());cell.clear()}
            c=='\n'&&!quote -> {row.add(cell.toString().trimEnd('\r'));cell.clear();result.add(row);row=mutableListOf()}
            else -> cell.append(c)
        }}
        require(!quote){"Unclosed CSV quote"};if(cell.isNotEmpty()||row.isNotEmpty()){row.add(cell.toString());result.add(row)};return result
    }
}
