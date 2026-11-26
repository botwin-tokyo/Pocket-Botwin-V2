package com.pocketbotwin.feature.shopping

import com.pocketbotwin.core.model.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ShoppingOverlayTest {
    @Test fun remoteRefreshCannotEraseOfflineEditAndUnknownCategorySurvives() {
        val item=ShoppingItem("i","l","Apples",categoryId="new-server-category",revision=2)
        val change=ShoppingWrite("key","updateItem","l","i",buildJsonObject {put("pickedUp",true)},2)
        val disk=ShoppingDisk(snapshots=mapOf("l" to ShoppingSnapshot(ShoppingList("l","Groceries"),listOf(item))),pending=listOf(change))
        assertTrue(disk.visibleItems("l").single().pickedUp)
        assertFalse(disk.snapshots.getValue("l").items.single().pickedUp)
        assertEquals("new-server-category",disk.visibleItems("l").single().categoryId)
        assertEquals(disk,Json.decodeFromString<ShoppingDisk>(Json.encodeToString(disk)))
    }
    @Test fun createThenEditThenRemoveIsDeterministic() {
        val create=ShoppingWrite("a","createItem","l","i",buildJsonObject {put("name","Apples")})
        val edit=ShoppingWrite("b","updateItem","l","i",buildJsonObject {put("quantity","2 bags")})
        val disk=ShoppingDisk(pending=listOf(create,edit))
        assertEquals("2 bags",disk.visibleItems("l").single().quantity)
        assertTrue(disk.copy(pending=disk.pending+ShoppingWrite("c","removeItem","l","i")).visibleItems("l").isEmpty())
    }
}
