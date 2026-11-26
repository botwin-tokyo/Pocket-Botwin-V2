package com.pocketbotwin.core.contracts

/** Native persisted snapshot; adapters never reach into feature databases. No missing-row deletion inference. */
data class HealthExportRecord(val source:String,val identity:String,val payload:String,val deleted:Boolean=false)
fun interface HealthExportSource {
    /** A source-local read transaction, paginated internally, with explicit durable tombstones. */
    suspend fun snapshot(consume:suspend (HealthExportRecord)->Unit)
}
