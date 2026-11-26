package com.pocketbotwin.feature.skills

import com.pocketbotwin.core.model.AgentSkill
import org.junit.Assert.*
import org.junit.Test

class SkillsFilterTest {
    @Test fun searchesDescriptionAndCategoryWithoutCollapsingNames() {
        val entries = listOf(AgentSkill("a", "Notes", "Summarize research", "Writing"), AgentSkill("b", "Notes", "Find saved references"), AgentSkill("c", "Calendar", "Plan work", "Planning"))
        assertEquals(listOf("a"), filterSkills(entries, " RESEARCH ", null).map { it.id })
        assertEquals(listOf("a"), filterSkills(entries, "writing", null).map { it.id })
        assertEquals(listOf("b"), filterSkills(entries, "", "Uncategorized").map { it.id })
        assertEquals(2, filterSkills(entries, "notes", null).size)
        assertTrue(filterSkills(entries, "missing", null).isEmpty())
    }
}
