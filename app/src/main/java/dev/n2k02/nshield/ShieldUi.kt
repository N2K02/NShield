package dev.n2k02.nshield

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.Image
import dev.n2k02.theme.N2K02SettingsGroup
import dev.n2k02.theme.N2K02SettingsRow
import dev.n2k02.theme.N2K02DashboardStatusChip
import dev.n2k02.theme.N2K02DashboardTone
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

internal data class InstalledApp(val pkg:String,val title:String,val present:Boolean=true)

internal object TrafficMetrics {
    fun mbps(current:Long,previous:Long,elapsedMs:Long):Double =
        if(current<0||previous<0||current<previous||elapsedMs<=0)0.0
        else (current-previous).toDouble()*8.0/(elapsedMs.toDouble()*1000.0)
    fun bytes(value:Long):String {
        val n=value.coerceAtLeast(0)
        val scale=when{n>=1_073_741_824L->1_073_741_824.0;n>=1_048_576L->1_048_576.0;n>=1024L->1024.0;else->1.0}
        val unit=when(scale){1_073_741_824.0->"GiB";1_048_576.0->"MiB";1024.0->"KiB";else->"B"}
        return if(scale==1.0)"$n B" else String.format(Locale.ROOT,"%.1f %s",n/scale,unit)
    }
    fun combined(wifi:InterfaceTraffic?,mobile:InterfaceTraffic?):Pair<Double,Double>?{
        if(wifi==null&&mobile==null)return null
        return (wifi?.downMbps?:0.0)+(mobile?.downMbps?:0.0) to (wifi?.upMbps?:0.0)+(mobile?.upMbps?:0.0)
    }
    fun speed(value:Double)=String.format(Locale.ROOT,"%.1f Mbps",value.takeIf{it.isFinite()&&it>=0.0}?:0.0)
}

internal object HomePowerPolicy {
    fun canToggle(changing:Boolean,desiredEnabled:Boolean,needsStop:Boolean):Boolean =
        !changing && (desiredEnabled || !needsStop)
}

@Composable
internal fun HomeHeading(text:String){
    Text(text,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
}

@Composable
internal fun HomeTrafficMetric(label:String,icon:ImageVector,rate:Double?,modifier:Modifier=Modifier){
    Column(modifier,verticalArrangement=Arrangement.spacedBy(4.dp)){
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
            Icon(icon,null,modifier=Modifier.size(18.dp),tint=MaterialTheme.colorScheme.primary)
            Text(label,style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(rate?.let{TrafficMetrics.speed(it)}?:"— Mbps",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
    }
}

@Composable
internal fun SectionHeading(text:String){
    Text(text,Modifier.padding(start=12.dp,top=12.dp,bottom=4.dp),style=MaterialTheme.typography.labelLarge,
        color=MaterialTheme.colorScheme.primary,fontWeight=FontWeight.SemiBold)
}

@Composable
internal fun SettingsTile(icon:ImageVector,title:String,description:String,onClick:()->Unit,enabled:Boolean=true){
    N2K02SettingsRow(title=title,icon=icon,subtitle=description,enabled=enabled,onClick=onClick)
}

@Composable
internal fun SettingsGroup(title:String?=null,content:@Composable ColumnScope.()->Unit){
    N2K02SettingsGroup(title=title,content=content)
}

@Composable
internal fun LinkTile(title:String,icon:ImageVector,ready:Boolean,rate:Double,bytes:Long,modifier:Modifier=Modifier,nativeTraffic:InterfaceTraffic?=null,nativeMode:Boolean=false){
    Card(modifier=modifier,shape=RoundedCornerShape(24.dp),
        colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerHigh)){
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                Icon(icon,null,tint=if(ready)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.size(20.dp))
                Text(title,style=MaterialTheme.typography.titleSmall)
            }
            Text(if(ready)"Available" else "Not acquired",style=MaterialTheme.typography.labelMedium,
                color=MaterialTheme.colorScheme.onSurfaceVariant)
            Text(if(nativeMode&&nativeTraffic==null)"—" else TrafficMetrics.speed(if(nativeMode)nativeTraffic!!.downMbps else rate),style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.SemiBold)
            if(nativeMode&&nativeTraffic!=null){
                Text("Download",style=MaterialTheme.typography.labelSmall)
                Text("↑ "+TrafficMetrics.speed(nativeTraffic.upMbps),style=MaterialTheme.typography.bodySmall)
                Text(TrafficMetrics.bytes(nativeTraffic.totalBytes)+" observed",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }else Text(if(nativeMode)"Interface data unavailable" else TrafficMetrics.bytes(bytes)+" forwarded",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun StatusPill(text:String,positive:Boolean){
    N2K02DashboardStatusChip(text=text,tone=if(positive)N2K02DashboardTone.GOOD else N2K02DashboardTone.NEUTRAL)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AppPicker(title:String,description:String,query:String,onQuery:(String)->Unit,selected:Set<String>,
    exclusions:Set<String>,isExclusion:Boolean,editable:Boolean,onToggle:(String,Boolean)->Unit,modifier:Modifier=Modifier){
    val context=LocalContext.current
    val installed by produceState<List<InstalledApp>?>(null,context){
        value=withContext(Dispatchers.IO){
            runCatching{
                val pm=context.packageManager
                pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)
                    .filter{it.activityInfo.packageName!=context.packageName}
                    .distinctBy{it.activityInfo.packageName}
                    .map{InstalledApp(it.activityInfo.packageName,it.loadLabel(pm).toString())}
                    .sortedWith(compareBy({it.title.lowercase(Locale.ROOT)},{it.pkg}))
            }.getOrElse{emptyList()}
        }
    }
    var selectedOnly by remember { mutableStateOf(false) }
    val rows=remember(installed,selected,query,selectedOnly){
        val apps=installed.orEmpty()
        val known=apps.map{it.pkg}.toSet()
        (apps+selected.filter{it !in known}.sorted().map{InstalledApp(it,it,false)})
            .filter{(!selectedOnly||it.pkg in selected)&&(it.title.contains(query.trim(),true)||it.pkg.contains(query.trim(),true))}
    }
    Column(modifier.fillMaxSize().padding(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text(description,Modifier.padding(horizontal=6.dp,vertical=6.dp),style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(query,onQuery,Modifier.fillMaxWidth(),singleLine=true,shape=RoundedCornerShape(28.dp),
            label={Text("Search apps")},leadingIcon={Icon(Icons.Rounded.Search,null)},
            trailingIcon={if(query.isNotEmpty())IconButton(onClick={onQuery("")}){Icon(Icons.Rounded.Close,"Clear search")}})
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            FilterChip(selected=!selectedOnly,onClick={selectedOnly=false},label={Text("All apps")})
            FilterChip(selected=selectedOnly,onClick={selectedOnly=true},label={Text("Selected (${selected.size})")})
            Spacer(Modifier.weight(1f))
            Text("${rows.size}",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if(!editable) Text("Stop the active mode or restore system routing to edit.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error)
        if(installed==null){
            Box(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.Center){LoadingIndicator()}
        }else if(rows.isEmpty()){
            Box(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.Center){Text("No matching apps")}
        }else{
            LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(bottom=16.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                items(rows,key={it.pkg}){app->
                    val excluded=!isExclusion&&app.pkg in exclusions
                    val enabled=editable&&(!excluded||app.pkg in selected)
                    val checked=app.pkg in selected
                    Surface(shape=RoundedCornerShape(18.dp),color=MaterialTheme.colorScheme.surfaceContainerLow){
                        ListItem(
                            headlineContent={Text(app.title,maxLines=1,overflow=TextOverflow.Ellipsis)},
                            supportingContent={Text(app.pkg+when{excluded->" • excluded";!app.present->" • not currently visible";else->""},maxLines=2,overflow=TextOverflow.Ellipsis)},
                            leadingContent={AppIcon(app)},
                            trailingContent={Switch(checked=checked,onCheckedChange=null,enabled=enabled)},
                            modifier=Modifier.toggleable(value=checked,enabled=enabled,role=Role.Switch,onValueChange={onToggle(app.pkg,it)}),
                            colors=ListItemDefaults.colors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun AppIcon(app:InstalledApp){
    val context=LocalContext.current
    val px=with(LocalDensity.current){40.dp.roundToPx()}.coerceIn(32,128)
    val bitmap by produceState<ImageBitmap?>(null,app.pkg,app.present,px){
        value=if(!app.present)null else withContext(Dispatchers.IO){
            runCatching{
                val drawable=context.packageManager.getApplicationIcon(app.pkg).mutate()
                val b=Bitmap.createBitmap(px,px,Bitmap.Config.ARGB_8888)
                drawable.setBounds(0,0,px,px);drawable.draw(Canvas(b));b.asImageBitmap()
            }.getOrNull()
        }
    }
    Box(Modifier.size(44.dp),contentAlignment=Alignment.Center){
        val image=bitmap
        if(image!=null)Image(image,null,Modifier.size(40.dp))
        else Icon(Icons.Rounded.Apps,null,tint=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.size(32.dp))
    }
}
