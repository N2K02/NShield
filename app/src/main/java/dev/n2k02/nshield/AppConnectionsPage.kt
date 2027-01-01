package dev.n2k02.nshield

import android.content.Intent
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
internal fun AppConnectionsPage(excluded:Set<String>,modifier:Modifier=Modifier){
    val context=LocalContext.current
    val plan by ShieldState.routePlan.collectAsState()
    val active by ShieldState.nativeActive.collectAsState()
    val status by ShieldState.status.collectAsState()
    val audit by ShieldState.frameworkAudit.collectAsState()
    var query by rememberSaveable{mutableStateOf("")}
    var selected by rememberSaveable{mutableStateOf("ALL")}
    val filter=AppConnection.entries.firstOrNull{it.name==selected}
    val apps by produceState<List<Pair<InstalledApp,Int?>>?>(null,context){
        value=withContext(Dispatchers.IO){
            runCatching{
                val pm=context.packageManager
                val routing=SystemRouting(context)
                pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)
                    .filter{it.activityInfo.packageName!=context.packageName}
                    .distinctBy{it.activityInfo.packageName}
                    .map{
                        val pkg=it.activityInfo.packageName
                        InstalledApp(pkg,it.loadLabel(pm).toString()) to routing.selectionUids(setOf(pkg)).singleOrNull()
                    }
            }.getOrElse{emptyList()}
        }
    }
    val snapshot by produceState<AppRoutingSnapshot?>(null,context,plan,active,status,audit){
        value=null
        value=withContext(Dispatchers.IO){runCatching{SystemRouting(context).appRoutingSnapshot()}.getOrNull()}
    }
    val rows=remember(apps,snapshot,excluded){
        apps.orEmpty().map{(app,uid)->
            AppConnectionRow(app,snapshot?.let{AppRoutingPolicy.classify(app.pkg,uid,excluded,it)}?:AppConnection.UNKNOWN)
        }
    }
    val shown=remember(rows,filter,query){AppRoutingPolicy.filter(rows,filter,query)}
    Column(modifier.fillMaxSize().padding(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text(if(active&&audit!=RoutingAuditResult.CELLULAR)"Assigned connections • Android route verification unavailable or pending."
            else "Configured connections • Not live per-app traffic.",
            Modifier.padding(horizontal=6.dp,vertical=6.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(query,{query=it},Modifier.fillMaxWidth(),singleLine=true,shape=RoundedCornerShape(28.dp),
            label={Text("Search apps")},leadingIcon={Icon(Icons.Rounded.Search,null)},
            trailingIcon={if(query.isNotEmpty())IconButton(onClick={query=""}){Icon(Icons.Rounded.Close,"Clear search")}})
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            FilterChip(selected=selected=="ALL",onClick={selected="ALL"},label={Text("All")})
            AppConnection.entries.forEach{connection->
                FilterChip(selected=selected==connection.name,onClick={selected=connection.name},label={Text(connection.label)})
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
                    Surface(shape=RoundedCornerShape(18.dp),color=MaterialTheme.colorScheme.surfaceContainerLow){
                        ListItem(headlineContent={Text(row.app.title,maxLines=1,overflow=TextOverflow.Ellipsis)},
                            supportingContent={Text(row.connection.label,color=if(row.connection==AppConnection.ACCELERATOR)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)},
                            leadingContent={AppIcon(row.app)},
                            trailingContent={Icon(when(row.connection){
                                AppConnection.ACCELERATOR->Icons.Rounded.Speed
                                AppConnection.WIFI->Icons.Rounded.Wifi
                                AppConnection.MOBILE->Icons.Rounded.SignalCellularAlt
                                AppConnection.UNKNOWN->Icons.Rounded.Info
                            },null,tint=if(row.connection==AppConnection.ACCELERATOR)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)},
                            colors=ListItemDefaults.colors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow))
                    }
                }
            }
        }
    }
}
