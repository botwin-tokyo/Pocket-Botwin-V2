package com.pocketbotwin.adapter.v2

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ShoppingContractTest {
    private fun payload(total:Int=1,listId:String="list")=Json.parseToJsonElement("""{"list":{"id":"list","name":"Groceries","revision":1,"counts":{"total":$total,"pickedUp":0,"toBuy":1}},"items":[{"id":"item","listId":"$listId","name":"Apples","quantity":"2 bags","categoryId":"future-category","revision":2}],"categories":[]}""")
    @Test fun decodesTextQuantityAndPreservesUnknownCategories(){val s=V2ShoppingAdapter.snapshot(payload(),"list");assertEquals("2 bags",s.items.single().quantity);assertEquals("future-category",s.items.single().categoryId)}
    @Test fun incompleteSnapshotIsNotADeletion(){assertThrows(IllegalArgumentException::class.java){V2ShoppingAdapter.snapshot(payload(2),"list")}}
    @Test fun anotherListsItemsAreRejected(){assertThrows(IllegalArgumentException::class.java){V2ShoppingAdapter.snapshot(payload(listId="other"),"list")}}
}
