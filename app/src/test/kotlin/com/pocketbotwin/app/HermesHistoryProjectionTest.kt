package com.pocketbotwin.app

import com.pocketbotwin.core.model.*
import org.junit.Assert.*
import org.junit.Test

class HermesHistoryProjectionTest {
    @Test fun ancestorMessageHasDistinctKeysInParentAndBranchButStableReimportKey() {
        val node=NodeId("fixture-node");val parent=ConversationId("parent-projection");val branch=ConversationId("branch-projection")
        val parentId=HermesHistoryProjection.messageId(parent,node,"parent-session","21")
        val branchId=HermesHistoryProjection.messageId(branch,node,"parent-session","21")
        assertNotEquals(parentId,branchId)
        assertEquals(branchId,HermesHistoryProjection.messageId(branch,node,"parent-session","21"))
    }
    @Test fun legacyCompatibilityIsRestrictedToTheSameLocalProjection() {
        val node=NodeId("fixture-node");val parent=ConversationId("parent");val branch=ConversationId("branch")
        val old=Message(HermesHistoryProjection.legacyMessageId(node,"session","21"),parent,MessageRole.USER,"Saved")
        val repeated=old.copy(id=HermesHistoryProjection.messageId(parent,node,"session","21"))
        assertTrue(HermesHistoryProjection.isSameMessage(old.copy(id=repeated.id),repeated))
        val differentProjection=repeated.copy(conversationId=branch,id=HermesHistoryProjection.messageId(branch,node,"session","21"))
        assertFalse(HermesHistoryProjection.isSameMessage(old.copy(id=differentProjection.id),differentProjection))
    }
    @Test fun onlySameConversationRoleAndTextMayReuseAnExistingMessage() {
        val original=Message(MessageId("message"),ConversationId("projection"),MessageRole.ASSISTANT,"Saved")
        assertTrue(HermesHistoryProjection.isSameMessage(original,original.copy(createdAtEpochMillis=1)))
        assertFalse(HermesHistoryProjection.isSameMessage(original,original.copy(conversationId=ConversationId("other"))))
        assertFalse(HermesHistoryProjection.isSameMessage(original,original.copy(role=MessageRole.USER)))
        assertFalse(HermesHistoryProjection.isSameMessage(original,original.copy(text="Changed remotely")))
    }
    @Test fun toolOnlyPagesConsumeTheRawRowBudgetEvenWhenNoMessagesAreDisplayed() {
        val budget=HermesHistoryProjection.Budget(maxPages=32,maxRawRows=2000)
        repeat(20) { assertTrue(budget.acceptPage(100)) }
        assertFalse(budget.acceptPage(100))
    }
    @Test fun pageBudgetBoundsEmptyOrTinyResponsesIndependently() {
        val budget=HermesHistoryProjection.Budget(maxPages=2,maxRawRows=2000)
        assertTrue(budget.acceptPage(0));assertTrue(budget.acceptPage(1));assertFalse(budget.acceptPage(0))
        assertFalse(HermesHistoryProjection.Budget().acceptPage(-1))
        assertFalse(HermesHistoryProjection.Budget().acceptPage(101))
    }
}
