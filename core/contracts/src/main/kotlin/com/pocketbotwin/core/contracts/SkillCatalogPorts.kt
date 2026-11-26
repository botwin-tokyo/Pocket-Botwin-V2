package com.pocketbotwin.core.contracts

import com.pocketbotwin.core.model.*

fun interface SkillCatalogClient { suspend fun fetch(profile: ConnectionProfile): SkillCatalogResult }
interface SkillCatalogStore {
    suspend fun read(source: SkillCatalogSource): SkillCatalogSnapshot?
    suspend fun write(snapshot: SkillCatalogSnapshot)
    suspend fun retain(sources: Set<SkillCatalogSource>)
}
