package dev.n2k02.nshield

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Dedicated diagnostics page; retains the existing capability and calibration cards. */
@Composable
internal fun NetworkDiagnosticsPage(state:PrivilegeState?,busy:Boolean){
    val context=LocalContext.current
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
        Card(shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)){
            Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text("Native network capabilities",style=MaterialTheme.typography.titleMedium)
                Text(if(active)"Rust local planning server • Automatic link optimisation" else "Rust local planning server starts with NShield",style=MaterialTheme.typography.bodySmall)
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
                Text("Compare independent downloads, then split a parallel test according to measured speeds. Uses Cloudflare, about 8 MiB total (up to 5.75 MiB mobile) plus overhead. Recent results inform the next Start; active routes are unchanged.",style=MaterialTheme.typography.bodySmall)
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
