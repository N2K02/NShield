package dev.n2k02.nshield

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SettingsInputAntenna
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Follows VRec's Shizuku connection page, with NShield-specific grants. */
@Composable
internal fun ShizukuSettingsPage(state:PrivilegeState?,busy:Boolean,onRefresh:()->Unit,onAuthorize:()->Unit,onGrant:()->Unit){
    val context=LocalContext.current
    val ready=state?.ready==true
    val connected=state?.serverOnline==true
    val authorized=state?.shellAuthorized==true
    val active by ShieldState.nativeActive.collectAsState()
    val wifiReady by ShieldState.wifiReady.collectAsState()
    val mobileReady by ShieldState.mobileReady.collectAsState()
    val scope=rememberCoroutineScope()
    var testing by remember{mutableStateOf(false)}
    var result by remember{mutableStateOf<LinkCalibration?>(null)}
    var testMessage by remember{mutableStateOf("")}
    var multipath by remember{mutableStateOf("Checking")}
    LaunchedEffect(Unit){multipath=withContext(Dispatchers.IO){MultipathCapability.status()}}
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(14.dp)){
        Card(shape=RoundedCornerShape(28.dp),colors=CardDefaults.cardColors(containerColor=if(ready)MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh)){
            Column(Modifier.fillMaxWidth().padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                    Icon(Icons.Rounded.SettingsInputAntenna,null,modifier=Modifier.size(30.dp),tint=MaterialTheme.colorScheme.primary)
                    Column{
                        Text("Shizuku status",style=MaterialTheme.typography.titleLarge)
                        Text("Secure shell service",style=MaterialTheme.typography.bodySmall)
                    }
                }
                StatusPill(if(state==null)"Checking connection" else if(ready)"CONNECTED · SHELL READY" else "ACTION REQUIRED",ready)
                Text(state?.detail?:"Checking live Shizuku authorization.",style=MaterialTheme.typography.bodyMedium)
            }
        }
        Card(shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)){
            Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(14.dp)){
                Text("Connection diagnostics",style=MaterialTheme.typography.titleMedium)
                ShizukuDiagnosticRow("Server",if(state==null)"CHECKING" else if(connected)"ONLINE" else "OFFLINE",connected)
                HorizontalDivider()
                ShizukuDiagnosticRow("Shell access",if(state==null)"CHECKING" else if(authorized)"GRANTED" else "NOT VERIFIED",authorized)
                HorizontalDivider()
                ShizukuDiagnosticRow("Shell identity",if(authorized)"UID 2000" else "NOT VERIFIED",authorized)
                HorizontalDivider()
                ShizukuDiagnosticRow("Network permission",if(state==null)"CHECKING" else if(state.writeGranted)"GRANTED" else "REQUIRED",state?.writeGranted==true)
                HorizontalDivider()
                ShizukuDiagnosticRow("Usage access",if(state?.usageGranted==true)"GRANTED" else "OPTIONAL",state?.usageGranted==true)
            }
        }
        Card(shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)){
            Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text("Manage access",style=MaterialTheme.typography.titleMedium)
                when(state?.action){
                    SetupAction.CONNECT->Button(enabled=!busy,onClick={
                        val opened=runCatching{
                            val intent=context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                                ?:context.packageManager.getLaunchIntentForPackage("dev.n2k02.localadb")
                            if(intent==null)false else {context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));true}
                        }.getOrDefault(false)
                        if(!opened)runCatching{context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://shizuku.rikka.app/guide/setup/")))}
                        onRefresh()
                    },modifier=Modifier.fillMaxWidth()){Text("Open Shizuku")}
                    SetupAction.AUTHORIZE->Button(enabled=!busy,onClick=onAuthorize,modifier=Modifier.fillMaxWidth()){Text("Grant Shizuku access")}
                    SetupAction.GRANT->Button(enabled=!busy,onClick=onGrant,modifier=Modifier.fillMaxWidth()){Text(if(busy)"Granting…" else "Grant network permission")}
                    else->{}
                }
                if(state!=null&&!ready)OutlinedButton(enabled=!busy,onClick={
                    runCatching{context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://shizuku.rikka.app/guide/setup/")))}
                },modifier=Modifier.fillMaxWidth()){Text("Shizuku setup guide")}
                if(ready&&state?.usageGranted!=true){
                    OutlinedButton(enabled=!busy,onClick={
                        runCatching{context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))}
                    },modifier=Modifier.fillMaxWidth()){Text("Grant optional Usage Access")}
                    Text("Allows historical app traffic estimates for smarter automatic distribution. Not required.",style=MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(enabled=!busy,onClick=onRefresh,modifier=Modifier.fillMaxWidth()){Text("Refresh connection status")}
                Text("Android system routing • No VPN",style=MaterialTheme.typography.bodySmall)
            }
        }
        Card(shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)){
            Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text("Native network capabilities",style=MaterialTheme.typography.titleMedium)
                for(name in listOf("NETWORK_FACTORY","MANAGE_TEST_NETWORKS","CREATE_APP_SPECIFIC_NETWORK")){
                    val grant=state?.grants?.firstOrNull{it.name==name}?.granted
                    ShizukuDiagnosticRow(when(name){"NETWORK_FACTORY"->"Network factory";"MANAGE_TEST_NETWORKS"->"Test networks";else->"App-specific network"},when(grant){true->"GRANTED";false->"DENIED";null->"UNKNOWN"},grant==true)
                }
                Text("MPTCP: "+multipath,style=MaterialTheme.typography.bodySmall)
                Text("Test-network or socket access does not establish a virtual default Wi-Fi or a bonded connection.",style=MaterialTheme.typography.bodySmall)
            }
        }
        Card(shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)){
            Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text("Parallel link calibration",style=MaterialTheme.typography.titleMedium)
                Text("Compare independent HTTPS transfers over Wi-Fi and mobile, then run both together. Uses Cloudflare, about 8 MiB total (4 MiB mobile) plus overhead. Recent results inform the next Start; active routes are unchanged.",style=MaterialTheme.typography.bodySmall)
                FilledTonalButton(enabled=active&&wifiReady&&mobileReady&&!testing&&!busy,onClick={
                    testing=true;result=null;testMessage=""
                    scope.launch{
                        try{
                            result=ParallelLinkProbe.run(context.applicationContext)
                            testMessage=if(result==null)"Test incomplete — keep both networks connected and retry." else "Calibration measured. Applies on next Start if the same networks remain available."
                        }catch(e:CancellationException){throw e}
                        catch(_:Exception){testMessage="Calibration failed."}
                        finally{testing=false}
                    }
                },modifier=Modifier.fillMaxWidth()){Text(if(testing)"Testing both links…" else "Test both connections")}
                if(!active)Text("Start NShield to keep both physical links available.",style=MaterialTheme.typography.bodySmall)
                result?.let{r->
                    fun rate(k:Int)=String.format(java.util.Locale.ROOT,"%.1f Mbps",k/1000.0)
                    Text("Wi-Fi only: "+rate(r.wifiSolo.kbps))
                    Text("Mobile only: "+rate(r.mobileSolo.kbps))
                    Text("Parallel combined: "+rate(r.parallel.combinedKbps),style=MaterialTheme.typography.titleLarge)
                    Text("Parallel Wi-Fi "+rate(r.parallel.wifi.kbps)+" / mobile "+rate(r.parallel.mobile.kbps),style=MaterialTheme.typography.bodySmall)
                    val best=maxOf(r.wifiSolo.kbps,r.mobileSolo.kbps)
                    val gain=if(best>0)(r.parallel.combinedKbps.toDouble()/best-1)*100 else 0.0
                    Text(String.format(java.util.Locale.ROOT,"Measured change vs fastest solo link: %+.1f%%",gain),style=MaterialTheme.typography.bodyMedium)
                    Text("Overlapping read windows: "+r.parallel.overlapMs+" ms. Independent HTTPS transfers, not proof of single-app bonding.",style=MaterialTheme.typography.bodySmall)
                }
                if(testMessage.isNotEmpty())Text(testMessage,style=MaterialTheme.typography.bodySmall)
            }
        }
    }
}
@Composable private fun ShizukuDiagnosticRow(label:String,badge:String,good:Boolean){
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        Text(label,modifier=Modifier.weight(1f))
        StatusPill(badge,good)
    }
}
