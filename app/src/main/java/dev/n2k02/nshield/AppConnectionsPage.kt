package dev.n2k02.nshield

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AppConnectionsPage(excluded:Set<String>,editable:Boolean,onToggle:(String,Boolean)->Unit,modifier:Modifier=Modifier){
    val context=LocalContext.current
    var query by rememberSaveable{mutableStateOf("")}
    var selected by rememberSaveable{mutableStateOf(AcceleratorFilter.ALL.name)}
    val filter=AcceleratorFilter.entries.firstOrNull{it.name==selected}?:AcceleratorFilter.ALL
    val apps by produceState<List<AcceleratorApp>?>(null,context){
        value=withContext(Dispatchers.IO){runCatching{AppCatalog.all(context)}.getOrElse{emptyList()}}
    }
    val shown=remember(apps,excluded,filter,query){AcceleratorSelection.filter(apps.orEmpty(),excluded,filter,query)}
    Column(modifier.fillMaxSize().padding(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text(if(editable)"Acceleration enabled for all supported apps by default. Turn off individual apps to leave their normal Android routing."
            else "Stop NShield to change app selection. Protected apps remain Android-managed.",
            Modifier.padding(horizontal=6.dp,vertical=6.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(query,{query=it},Modifier.fillMaxWidth(),singleLine=true,shape=RoundedCornerShape(28.dp),
            label={Text("Search apps")},leadingIcon={Icon(Icons.Rounded.Search,null)},
            trailingIcon={if(query.isNotEmpty())IconButton(onClick={query=""}){Icon(Icons.Rounded.Close,"Clear search")}})
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            AcceleratorFilter.entries.forEach{item->
                FilterChip(selected=filter==item,onClick={selected=item.name},label={Text(item.label)})
            }
        }
        Text("${shown.size} apps",Modifier.padding(horizontal=6.dp),style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(apps==null){
            Box(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.Center){LoadingIndicator()}
        }else if(shown.isEmpty()){
            Box(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.Center){Text("No matching apps")}
        }else{
            LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(bottom=16.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                items(shown,key={it.app.pkg}){row->
                    val enabled=AcceleratorSelection.enabled(row,excluded)
                    Surface(shape=RoundedCornerShape(18.dp),color=MaterialTheme.colorScheme.surfaceContainerLow){
                        ListItem(headlineContent={Text(row.app.title,maxLines=1,overflow=TextOverflow.Ellipsis)},
                            supportingContent={Text(if(row.uid==null)"Android managed" else if(enabled)"Accelerator enabled" else "Normal connection",
                                color=if(enabled)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)},
                            leadingContent={AppIcon(row.app)},
                            trailingContent={Switch(checked=enabled,enabled=editable&&row.uid!=null,onCheckedChange={onToggle(row.app.pkg,it)})},
                            colors=ListItemDefaults.colors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow))
                    }
                }
            }
        }
    }
}
