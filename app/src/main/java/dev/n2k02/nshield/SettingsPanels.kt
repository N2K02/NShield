package dev.n2k02.nshield
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

@Composable internal fun InfoCard(icon:ImageVector,title:String,description:String){
    Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.primaryContainer)){
        Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Icon(icon,null,Modifier.size(30.dp))
            Text(title,style=MaterialTheme.typography.titleLarge)
            Text(description,style=MaterialTheme.typography.bodyMedium)
        }
    }
}
@Composable internal fun ChoiceTile(icon:ImageVector,title:String,description:String,selected:Boolean,enabled:Boolean,onClick:()->Unit){
    ListItem(headlineContent={Text(title)},supportingContent={Text(description)},leadingContent={Icon(icon,null)},
        trailingContent={RadioButton(selected=selected,onClick=null,enabled=enabled)},
        modifier=Modifier.selectable(selected=selected,enabled=enabled,role=Role.RadioButton,onClick=onClick),colors=ListItemDefaults.colors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow))
}
@Composable internal fun ValueTile(title:String,value:String){
    ListItem(headlineContent={Text(title)},trailingContent={Text(value,style=MaterialTheme.typography.labelLarge)},colors=ListItemDefaults.colors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow))
}
@Composable internal fun StatusTile(title:String,description:String,ok:Boolean){
    ListItem(headlineContent={Text(title)},supportingContent={Text(description)},leadingContent={Icon(if(ok)Icons.Rounded.CheckCircle else Icons.Rounded.Info,null,tint=if(ok)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)},colors=ListItemDefaults.colors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow))
}
@Composable internal fun PrivilegesPanel(state:PrivilegeState?,busy:Boolean,onRefresh:()->Unit,onAuthorize:()->Unit,onGrant:()->Unit,onDone:()->Unit){
    InfoCard(if(state?.ready==true)Icons.Rounded.CheckCircle else Icons.Rounded.VpnKey,state?.title?:"Checking permissions",state?.detail?:"Reading current authorization.")
    SectionHeading("Required for system mode")
    SettingsGroup{
        StatusTile("Shizuku authorization",when(state?.connection){
            ShellConnection.AUTHORIZED->"Connected • shell UID 2000"
            ShellConnection.UNAUTHORIZED->"Not authorized"
            ShellConnection.UNSUPPORTED->"Unsupported shell identity"
            ShellConnection.OFFLINE->"Not connected"
            null->"Checking"
        },state?.connection==ShellConnection.AUTHORIZED)
        StatusTile("Write secure settings",if(state?.writeGranted==true)"Granted to NShield" else if(state==null)"Checking" else "Not granted",state?.writeGranted==true)
    }
    when(state?.action){
        SetupAction.READY->Button(onClick=onDone,modifier=Modifier.fillMaxWidth().heightIn(min=52.dp)){Text("Done")}
        SetupAction.AUTHORIZE->Button(enabled=!busy,onClick=onAuthorize,modifier=Modifier.fillMaxWidth()){Text("Authorize Shizuku")}
        SetupAction.GRANT->Button(enabled=!busy,onClick=onGrant,modifier=Modifier.fillMaxWidth()){Text(if(busy)"Granting…" else "Grant permission")}
        else->{}
    }
    OutlinedButton(onClick=onRefresh,enabled=!busy,modifier=Modifier.fillMaxWidth()){Icon(Icons.Rounded.Refresh,null);Spacer(Modifier.width(8.dp));Text("Refresh status")}
    var advanced by remember{mutableStateOf(false)}
    SettingsGroup{
        SettingsTile(Icons.Rounded.Info,"Advanced shell permissions","Optional technical details",{advanced=!advanced})
        if(advanced)state?.grants.orEmpty().forEach{g->
            StatusTile(g.name,when{
                g.name=="NETWORK_STACK"->"Not required by NShield • "+if(g.granted==true)"granted" else "not granted"
                g.granted==true->"Granted to shell"
                g.granted==false->"Not granted to shell"
                else->"Unknown"
            },g.granted==true)
        }
    }
    Text("Shell authorization is separate from NShield's own permission. Local VPN mode does not require Shizuku.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
}
@Composable internal fun DnsPanel(items:List<DnsEndpoint>,selected:DnsEndpoint,editable:Boolean,onSelect:(DnsEndpoint)->Unit,onSave:(DnsEndpoint)->Unit,onDelete:(DnsEndpoint)->Unit){
    var editing by remember{mutableStateOf<DnsEndpoint?>(null)}
    var dialog by remember{mutableStateOf(false)}
    var deleting by remember{mutableStateOf<DnsEndpoint?>(null)}
    var testing by remember{mutableStateOf(false)}
    var testResult by remember(selected.id,selected.endpoint){mutableStateOf("")}
    val scope=rememberCoroutineScope()
    val context=LocalContext.current
    InfoCard(Icons.Rounded.Dns,"DNS over HTTPS","Choose a resolver for optional DNS filtering. These URLs do not change DNS in system mode or the local VPN accelerator.")
    SettingsGroup{
        ListItem(headlineContent={Text("Selected resolver")},supportingContent={Text(selected.title+"\n"+selected.endpoint)},leadingContent={Icon(Icons.Rounded.CheckCircle,null)})
        Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedButton(onClick={
                val clipboard=context.getSystemService(android.content.ClipboardManager::class.java)
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("DNS URL",selected.endpoint))
            },modifier=Modifier.weight(1f)){Text("Copy URL")}
            Button(enabled=editable&&!testing,onClick={scope.launch{
                testing=true
                try{testResult=DnsProbe.test(selected)}finally{testing=false}
            }},modifier=Modifier.weight(1f)){Text(if(testing)"Testing…" else "Test DNS")}
        }
        if(testResult.isNotEmpty())Text(testResult,Modifier.padding(12.dp),style=MaterialTheme.typography.bodyMedium)
        Text("Test sends one example.com query using the current network.",Modifier.padding(12.dp),style=MaterialTheme.typography.bodySmall)
    }
    SectionHeading("Built-in resolvers")
    SettingsGroup{
        items.filter{!it.custom}.forEach{item->ChoiceTile(Icons.Rounded.Dns,item.title,item.endpoint,item.id==selected.id,editable&&!testing){onSelect(item)}}
    }
    SectionHeading("Custom resolvers")
    SettingsGroup{
        items.filter{it.custom}.forEach{item->
            ChoiceTile(Icons.Rounded.Dns,item.title,item.endpoint,item.id==selected.id,editable){onSelect(item)}
            Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),horizontalArrangement=Arrangement.End){
                TextButton(enabled=editable&&!testing,onClick={editing=item;dialog=true}){Text("Edit")}
                TextButton(enabled=editable&&!testing,onClick={deleting=item}){Text("Remove")}
            }
        }
        if(items.none{it.custom})ListItem(headlineContent={Text("No custom resolvers yet")},supportingContent={Text("Add a provider using its HTTPS DNS endpoint.")})
    }
    Button(enabled=editable&&!testing&&items.count{it.custom}<DnsCatalog.LIMIT,onClick={editing=null;dialog=true},modifier=Modifier.fillMaxWidth().heightIn(min=52.dp)){
        Icon(Icons.Rounded.Add,null);Spacer(Modifier.width(8.dp));Text("Add DNS resolver")
    }
    if(!editable)Text("Stop the active mode before editing DNS.",style=MaterialTheme.typography.bodySmall)
    if(dialog){
        val old=editing
        var name by remember(old){mutableStateOf(old?.title?:"")}
        var url by remember(old){mutableStateOf(old?.endpoint?:"")}
        val n=DnsCatalog.validName(name);val u=DnsCatalog.validUrl(url)
        val duplicate=u!=null&&items.any{it.id!=old?.id&&it.endpoint==u}
        AlertDialog(onDismissRequest={dialog=false},title={Text(if(old==null)"Add DNS resolver" else "Edit DNS resolver")},
            text={Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
                OutlinedTextField(name,{if(it.length<=64)name=it},label={Text("Provider name")},singleLine=true)
                OutlinedTextField(url,{if(it.length<=2048)url=it},label={Text("HTTPS DNS URL")},placeholder={Text("https://example.com/dns-query")},isError=url.isNotBlank()&&(u==null||duplicate))
                Text(if(duplicate)"This endpoint is already listed." else "HTTPS endpoint accepting DNS wire-format POST requests. No user info or fragments.",style=MaterialTheme.typography.bodySmall)
            }},
            confirmButton={TextButton(enabled=editable&&n!=null&&u!=null&&!duplicate,onClick={if(n!=null&&u!=null){onSave(DnsEndpoint(old?.id?:"custom-"+java.util.UUID.randomUUID(),n,u,true));dialog=false}}){Text("Save")}},
            dismissButton={TextButton(onClick={dialog=false}){Text("Cancel")}})
    }
    deleting?.let{item->AlertDialog(onDismissRequest={deleting=null},title={Text("Remove "+item.title+"?")},text={Text("If selected, the default resolver will be restored.")},confirmButton={TextButton(enabled=editable,onClick={onDelete(item);deleting=null}){Text("Remove")}},dismissButton={TextButton(onClick={deleting=null}){Text("Cancel")}})}
}
