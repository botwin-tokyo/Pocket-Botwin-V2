package com.pocketbotwin.adapter.ring

import kotlin.math.*

data class SleepInputs(val tensors:List<FloatArray>,val invalid:Int,val zeros:Int,val padded:Int)

/** Reconstructed version-2 8ACC numerical pipeline; see sleep-classifier documentation. */
object SleepModelInputs {
    fun prepare(bins:List<RingSleepBin>,start:Long,endParameter:Long,quantileValues:List<Double>):SleepInputs {
        require(bins.size in 2 until 2880 && quantileValues.size==12000)
        require(quantileValues.all{it.isFinite()})
        val quantiles=(0..11).map { column ->Quantile((0..999).map{quantileValues[it*12+column]}) }
        val ticks=mutableListOf<Double>();val values=mutableListOf<Double>()
        var cumulative=0L;var previous=260;var zeros=0;var invalid=0;var observed=0
        bins.forEachIndexed { epoch,bin ->
            require(bin.motion.size==8 && bin.intervals.size<=255)
            val before=cumulative;val kept=mutableListOf<Pair<Double,Double>>()
            val entries=bin.intervals.map{require(it.size==3);listOf(it[0],it[1],if(it[2]>=65535)-1 else it[2])}
            entries.forEachIndexed loop@ { i,entry ->
                val delta=entry[1];val value=entry[2]
                require(delta in 0..255 && value in -32768..65535)
                if(delta<=0) {
                    if(value==0){zeros++;return@loop};if(value==-1){invalid++;return@loop}
                    if(epoch>0 && i==0)return@loop
                    if(i>0 && entries[i-1][2] !in listOf(-1,0))return@loop
                }
                cumulative+=delta
                if(value==0){zeros++;return@loop};if(value==-1){invalid++;return@loop}
                require(value>0){"Invalid interval"}
                observed++
                kept.add(cumulative.toDouble() to value.toDouble())
            }
            if(before!=cumulative) {if(kept.isEmpty())kept.add(cumulative.toDouble() to previous.toDouble()) else previous=kept.last().second.toInt()}
            require(kept.size<=88)
            kept.forEach{ticks.add(it.first);values.add(it.second)}
        }
        require(observed>=bins.size){"Insufficient observed intervals for local analysis"}
        require(ticks.size>=2 && ticks.last()<=bins.size*756L && ticks.zipWithNext().all{it.second>it.first}){"Insufficient or invalid interval timing"}
        val count=min(bins.size*60,ceil((ticks.last()-ticks.first())/12.5).toInt())
        val rr=FloatArray(bins.size*60);var j=0
        repeat(count) { i ->
            val x=ticks.first()+i*12.5
            while(j<ticks.size-2 && ticks[j+1]<=x)j++
            val value=values[j]+(values[j+1]-values[j])*(x-ticks[j])/(ticks[j+1]-ticks[j])
            rr[i]=((value-940.5)/225.94).toFloat()
        }
        val features=FloatArray(bins.size*12)
        bins.forEachIndexed { epoch,bin ->
            require(bin.motion.all{it in 0..0xffffffffL})
            val u=bin.motion.map{it.toDouble()}
            val m=mutableListOf(u[0]*1.1641532185403987e-10,u[1]*3.62051650966064e-08,u[2]*3.62051650966064e-08,bin.motion[3].toInt().toDouble())
            listOf(0.0 to .18000000715255737,-3.0 to 1493.0,-36.5 to 39.0,0.0 to 86.5).forEachIndexed { k,range ->m.add(range.first+(range.second-range.first)*u[k+4]*2.3283064370807974e-10) }
            val elapsed=epoch*30000.0;val duration=abs(endParameter-start).toDouble();val fraction=if(duration==0.0)0.0 else elapsed/duration
            m.add(elapsed/60000);m.add(fraction);m.add(if(duration==0.0)0.0 else cos(PI*fraction-PI/2));m.add(if(duration==0.0)0.0 else exp(-E*fraction))
            m.forEachIndexed { k,v ->features[epoch*12+k]=quantiles[k].value(v).toFloat() }
        }
        val elapsed=FloatArray(bins.size){((it*30.0/86400)*2-1).toFloat()}
        return SleepInputs(listOf(rr,elapsed,features),invalid,zeros,rr.size-count)
    }
    private class Quantile(q:List<Double>) {
        private val xs=mutableListOf<Double>();private val first=mutableListOf<Double>();private val last=mutableListOf<Double>()
        init {require(q.zipWithNext().all{it.second>=it.first});q.forEachIndexed { i,v ->if(xs.lastOrNull()==v)last[last.lastIndex]=i/999.0 else{xs.add(v);first.add(i/999.0);last.add(i/999.0)}}}
        fun value(v:Double):Double {
            if(v<=xs.first())return 0.0;if(v>=xs.last())return 1.0
            var j=xs.binarySearch(v);if(j<0)j=-j-2
            val w=(v-xs[j])/(xs[j+1]-xs[j])
            return .5*((first[j]+w*(first[j+1]-first[j]))+(last[j]+w*(last[j+1]-last[j])))
        }
    }
}
