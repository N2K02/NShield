package dev.n2k02.nshield

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class RouteRow(val route:RouteApp,val app:InstalledApp)

@Composable internal fun RouteAppsPage(plan:RoutePlan?,modifier:Modifier=Modifier){
    val context=LocalContext.current
    var search by remember{mutableStateOf("")}
    var mobileOnly by remember{mutableStateOf(false)}
    val rows by produceState<List<RouteRow>?>(null,plan){
        value=withContext(Dispatchers.IO){
            val pm=context.packageManager
            plan?.apps.orEmpty().map{route->
                val info=runCatching{pm.getApplicationInfo(route.pkg,0)}.getOrNull()
                RouteRow(route,InstalledApp(route.pkg,info?.let{pm.getApplicationLabel(it).toString()}?:route.pkg,info!=null))
            }.sortedBy{it.app.title.lowercase(java.util.Locale.ROOT)}
        }
    }
    Column(modifier.fillMaxSize().padding(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        InfoCard(Icons.Rounded.SwapHoriz,"Application routing","These are Android routing preferences for the current session, not live socket routes. Existing preferences are preserved.")
        if(plan==null){Text("Start system acceleration to view its routing plan.",Modifier.padding(12.dp));return@Column}
        OutlinedTextField(search,{search=it},modifier=Modifier.fillMaxWidth(),singleLine=true,leadingIcon={Icon(Icons.Rounded.Search,null)},label={Text("Search apps")},trailingIcon={if(search.isNotEmpty())IconButton(onClick={search=""}){Icon(Icons.Rounded.Close,"Clear search")}})
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            FilterChip(!mobileOnly,{mobileOnly=false},label={Text("All")})
            FilterChip(mobileOnly,{mobileOnly=true},label={Text("Mobile preferred")})
        }
        if(rows==null){Text("Loading apps…");return@Column}
        val shown=rows.orEmpty().filter{(!mobileOnly||it.route.preference!=RoutePreference.DEFAULT)&&(it.app.title.contains(search.trim(),true)||it.app.pkg.contains(search.trim(),true))}
        if(shown.isEmpty())Text("No matching apps.")
        LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(bottom=16.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            items(shown,key={it.app.pkg}){row->
                val description=when(row.route.preference){
                    RoutePreference.MOBILE->"Mobile preferred"
                    RoutePreference.EXISTING_MOBILE->"Existing mobile preference"
                    RoutePreference.DEFAULT->"Default network"
                }
                Surface(shape=RoundedCornerShape(18.dp),color=MaterialTheme.colorScheme.surfaceContainerLow){
                    ListItem(headlineContent={Text(row.app.title)},leadingContent={AppIcon(row.app)},
                        supportingContent={Text(description+(row.route.recentBytes?.let{" • "+TrafficMetrics.bytes(it)+" / 24 h"}?:""))},
                        trailingContent={Icon(if(row.route.preference==RoutePreference.DEFAULT)Icons.Rounded.Wifi else Icons.Rounded.SignalCellularAlt,null)},
                        colors=ListItemDefaults.colors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow))
                }
            }
        }
    }
}
