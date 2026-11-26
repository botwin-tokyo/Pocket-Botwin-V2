package com.pocketbotwin.core.contracts

import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

interface HealthMetricRepository {
    fun observeMetrics(start:Long,end:Long,limit:Int=2000):Flow<HealthMetricRange>
    fun observeMetricReceipts():Flow<List<MetricReceipt>>
    fun observeMetricKind(kind:String,start:Long,end:Long):Flow<HealthMetricRange> =
        observeMetrics(start,end,10000).map { range ->
            val rows=range.observations.filter {it.kind==kind}
            HealthMetricRange(rows,if(range.total==range.observations.size.toLong()) rows.size.toLong() else range.total)
        }
    suspend fun saveMetrics(receipt:MetricReceipt,observations:List<HealthMetricObservation>)
    suspend fun deleteMetrics(start:Long,end:Long):Int
    suspend fun exportMetrics(start:Long,end:Long,write:suspend (String)->Unit)
}
