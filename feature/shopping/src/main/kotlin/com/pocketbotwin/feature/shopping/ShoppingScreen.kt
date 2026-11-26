package com.pocketbotwin.feature.shopping

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.contracts.ShoppingService
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable fun ShoppingScreen(service:ShoppingService,onConnection:()->Unit) {
    val state by service.state.collectAsState()
    val scope=rememberCoroutineScope()
    val disk=state.disk
    val lists=disk.visibleLists()
    val selected=lists.firstOrNull {it.id==disk.selectedId}
    val listId=selected?.id
    val all=listId?.let(disk::visibleItems).orEmpty()
    val filtered=all.filter {when(disk.filter){"To buy"->!it.pickedUp;"Picked up"->it.pickedUp;else->true}}
    val categories=disk.snapshots[listId]?.categories?.takeIf{it.isNotEmpty()} ?: shoppingCategories
    val groups=categories+all.map {it.categoryId}.distinct().filter {id->categories.none{it.id==id}}.map {ShoppingCategory(it,"Other")}
    var listMenu by remember {mutableStateOf(false)}
    var newList by remember {mutableStateOf(false)}
    var edit by remember {mutableStateOf<ShoppingItem?>(null)}
    var removal by remember {mutableStateOf<List<ShoppingItem>?>(null)}
    var name by rememberSaveable(listId) {mutableStateOf(disk.drafts[listId]?.name.orEmpty())}
    var quantity by rememberSaveable(listId) {mutableStateOf(disk.drafts[listId]?.quantity.orEmpty())}
    var category by rememberSaveable(listId) {mutableStateOf(disk.drafts[listId]?.categoryId ?: "uncategorized")}
    fun saveDraft() {val value=ShoppingDraft(name,quantity,category);scope.launch{service.draft(value)}}
    LazyColumn(Modifier.fillMaxSize().testTag("shopping-page"),contentPadding=PaddingValues(12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Shopping",style=MaterialTheme.typography.headlineLarge)
                    Text("買い物",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
                }
                PageNumberBadge()
                TextButton(enabled=!state.busy,onClick={scope.launch{service.refresh()}}){Text("Refresh")}
            }
        }
        item {
            ClippedPanel(Modifier.fillMaxWidth()) {
                Text("SELECTED LIST",style=MaterialTheme.typography.labelSmall)
                Box {
                    Row(Modifier.fillMaxWidth().clickable {listMenu=true}.padding(vertical=8.dp).semantics {contentDescription="Choose shopping list"},verticalAlignment=Alignment.CenterVertically) {
                        Text(selected?.name ?: "Choose a list",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                        Text("⌄",style=MaterialTheme.typography.headlineSmall)
                    }
                    DropdownMenu(listMenu,{listMenu=false}) {
                        lists.forEach {list->DropdownMenuItem(text={Text(list.name)},onClick={listMenu=false;scope.launch {service.select(list.id);service.refresh()}})}
                        DropdownMenuItem(text={Text("New list")},onClick={listMenu=false;newList=true})
                    }
                }
                Text("${all.count{!it.pickedUp}} remaining · ${all.count{it.pickedUp}} picked up",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                if(lists.isEmpty())TextButton(onClick={newList=true},enabled=!state.broken){Text("Create your first list")}
            }
        }
        if(selected!=null) item {
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
                    OutlinedTextField(name,{name=it.take(200);saveDraft()},Modifier.weight(1f).testTag("shopping-name"),label={Text("Add an item")},singleLine=true,enabled=!state.broken)
                    OutlinedTextField(quantity,{quantity=it.take(200);saveDraft()},Modifier.width(82.dp).testTag("shopping-quantity"),label={Text("Qty")},singleLine=true,enabled=!state.broken)
                    FilledTonalButton(enabled=name.isNotBlank() && !state.broken,onClick={
                        val value=ShoppingDraft(name,quantity,category)
                        scope.launch {service.addItem(value);if(service.state.value.disk.drafts[listId]==null){name="";quantity=""}}
                    },shape=CutCornerShape(8.dp),colors=ButtonDefaults.filledTonalButtonColors(containerColor=MaterialTheme.colorScheme.primary,contentColor=MaterialTheme.colorScheme.onPrimary),contentPadding=PaddingValues(0.dp),modifier=Modifier.size(48.dp).semantics{contentDescription="Add shopping item"}) {Text("+",style=MaterialTheme.typography.headlineLarge)}
                }
                CategoryPicker(category,groups){category=it;saveDraft()}
                FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    listOf("All","To buy","Picked up").forEach {filter->FilterChip(disk.filter==filter,{scope.launch{service.filter(filter)}},label={Text(filter)},colors=FilterChipDefaults.filterChipColors(selectedContainerColor=MaterialTheme.colorScheme.primary,selectedLabelColor=MaterialTheme.colorScheme.onPrimary))}
                }
            }
        }
        if(selected!=null && filtered.isEmpty()) item {
            ClippedPanel(Modifier.fillMaxWidth()) {
                Text(if(all.isEmpty())"Your list is ready" else "Nothing here yet",style=MaterialTheme.typography.titleMedium)
                Text(if(all.isEmpty())"Add what you need above." else "No items match this filter.",style=MaterialTheme.typography.bodyMedium)
            }
        }
        groups.forEach {group->
            val rows=filtered.filter{it.categoryId==group.id}
            if(rows.isNotEmpty()) item(key="category-${group.id}") {
                var collapsed by rememberSaveable(listId,group.id) {mutableStateOf(false)}
                ClippedPanel(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.onSurface).clickable{collapsed=!collapsed}.padding(10.dp),verticalAlignment=Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {Text(group.name.uppercase(),style=MaterialTheme.typography.titleMedium,color=MaterialTheme.colorScheme.surface);if(group.japanese.isNotEmpty())Text(group.japanese,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.surface)}
                        Text("${rows.size}  ${if(collapsed)"＋" else "−"}",color=MaterialTheme.colorScheme.surface)
                    }
                    if(!collapsed)rows.forEachIndexed {index,item->
                        if(index>0)HorizontalDivider()
                        Row(Modifier.fillMaxWidth().padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically) {
                            Checkbox(item.pickedUp,{checked->scope.launch{service.updateItem(item,buildJsonObject{put("pickedUp",checked)})}},enabled=!state.broken,modifier=Modifier.semantics{contentDescription="${if(item.pickedUp)"Uncheck" else "Pick up"} ${item.name}"})
                            Column(Modifier.weight(1f).clickable{edit=item}.padding(vertical=10.dp).semantics {contentDescription="Edit ${item.name}"}) {
                                Text(item.name,style=MaterialTheme.typography.titleMedium,textDecoration=if(item.pickedUp)TextDecoration.LineThrough else null,color=if(item.pickedUp)MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                                if(item.quantity.isNotEmpty())Text(item.quantity,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                if(disk.pending.any {it.itemId==item.id})Text("Waiting to sync",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.primary)
                            }
                            IconButton(onClick={removal=listOf(item)},enabled=!state.broken,modifier=Modifier.semantics{contentDescription="Remove ${item.name}"}) {Text("×",style=MaterialTheme.typography.headlineSmall)}
                        }
                    }
                }
            }
        }
        if(all.any{it.pickedUp}) item {
            OutlinedButton(onClick={removal=all.filter{it.pickedUp}},enabled=!state.broken,modifier=Modifier.fillMaxWidth()){Text("Clear picked up (${all.count{it.pickedUp}})")}
        }
        items(disk.pending.filter{it.state in setOf(ShoppingWriteState.CONFLICT,ShoppingWriteState.REJECTED,ShoppingWriteState.UNCERTAIN,ShoppingWriteState.SENDING)},key={"issue-${it.key}"}) {write->
            ClippedPanel(Modifier.fillMaxWidth()) {
                Text("Needs attention",style=MaterialTheme.typography.titleMedium,color=MaterialTheme.colorScheme.error)
                Text(write.message.ifBlank{"Checking a saved request"})
                if(write.values.isNotEmpty())Text("Your change: "+write.values.entries.joinToString {"${it.key}: ${it.value.jsonPrimitive.content}"},style=MaterialTheme.typography.bodySmall)
                val server=disk.snapshots[write.listId]?.items?.firstOrNull{it.id==write.itemId}
                Text(server?.let{"Server: ${it.name} · ${it.quantity} · ${if(it.pickedUp)"Picked up" else "To buy"}"} ?: "Server item unavailable",style=MaterialTheme.typography.bodySmall)
                if(write.state in setOf(ShoppingWriteState.CONFLICT,ShoppingWriteState.REJECTED))FlowRow {
                    TextButton(enabled=!state.busy,onClick={scope.launch{service.resolve(write.key,false)}}){Text("Keep server")}
                    if(write.state==ShoppingWriteState.CONFLICT && server!=null)TextButton(enabled=!state.busy,onClick={scope.launch{service.resolve(write.key,true)}}){Text("Apply my change")}
                } else TextButton(enabled=!state.busy,onClick={scope.launch{service.retryUncertain(write.key)}}){Text("Retry saved request")}
            }
        }
        item {
            if(state.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(state.message,style=MaterialTheme.typography.bodySmall)
            if(disk.pending.isNotEmpty())Text("${disk.pending.size} pending change(s)",style=MaterialTheme.typography.labelSmall)
            disk.lastRefresh?.let {Text("Last refresh "+DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(it)),style=MaterialTheme.typography.labelSmall)}
            TextButton(onClick=onConnection){Text(if(state.configured)"Shopping connection" else "Connect Shopping")}
        }
    }
    if(newList) {
        var title by rememberSaveable {mutableStateOf("")}
        AlertDialog(onDismissRequest={newList=false},title={Text("New shopping list")},text={OutlinedTextField(title,{title=it.take(200)},label={Text("List name")},singleLine=true)},
            confirmButton={TextButton(enabled=title.isNotBlank(),onClick={scope.launch {val before=service.state.value.disk.visibleLists().map{it.id}.toSet();service.createList(title);if(service.state.value.disk.visibleLists().any{it.id !in before})newList=false}}){Text("Create")}},dismissButton={TextButton(onClick={newList=false}){Text("Cancel")}})
    }
    edit?.let {item->
        var title by rememberSaveable(item.id) {mutableStateOf(item.name)}
        var qty by rememberSaveable(item.id) {mutableStateOf(item.quantity)}
        var cat by rememberSaveable(item.id) {mutableStateOf(item.categoryId)}
        AlertDialog(onDismissRequest={edit=null},title={Text("Edit item")},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(title,{title=it.take(200)},label={Text("Name")});OutlinedTextField(qty,{qty=it.take(200)},label={Text("Quantity")});CategoryPicker(cat,groups){cat=it}
        }},confirmButton={TextButton(enabled=title.isNotBlank(),onClick={scope.launch{service.updateItem(item,buildJsonObject{put("name",title.trim());put("quantity",qty.trim());put("categoryId",cat)});if(service.state.value.disk.visibleItems(item.listId).any{it.id==item.id && it.name==title.trim() && it.quantity==qty.trim() && it.categoryId==cat})edit=null}}){Text("Save")}},dismissButton={TextButton(onClick={edit=null}){Text("Cancel")}})
    }
    removal?.let {items->AlertDialog(onDismissRequest={removal=null},title={Text("Remove ${items.size} item(s)?")},text={Text("Remove these selected items from the shared list: "+items.joinToString{it.name})},confirmButton={TextButton(onClick={scope.launch{service.removeItems(items);removal=null}}){Text("Remove")}},dismissButton={TextButton(onClick={removal=null}){Text("Cancel")}})}
}

@Composable private fun CategoryPicker(value:String,categories:List<ShoppingCategory>,onChange:(String)->Unit) {
    var expanded by remember {mutableStateOf(false)}
    Box {
        TextButton(onClick={expanded=true}){Text("Category: ${categories.firstOrNull{it.id==value}?.name ?: "Other"} ▾")}
        DropdownMenu(expanded,{expanded=false}){categories.forEach{category->DropdownMenuItem(text={Text(category.name)},onClick={expanded=false;onChange(category.id)})}}
    }
}
