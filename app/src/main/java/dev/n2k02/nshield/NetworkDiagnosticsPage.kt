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
    val devicePolicy by AdaptiveLivePolicy.policySnapshot.collectAsState()
    val autoCalibration by ParallelLinkProbe.automaticStatus.collectAsState()
    val singleLink by ShieldState.singleLink.collectAsState()
    val mobileOnly=singleLink==SingleLink.MOBILE
    val linkLabel=if(mobileOnly)"Mobile data" else "Wi-Fi"
    val desired by ShieldRun.enabled.collectAsState()
    var wifiResult by remember(singleLink){mutableStateOf<WifiParallelReading?>(null)}
    val wifiReady by ShieldState.wifiReady.collectAsState()
    val mobileReady by ShieldState.mobileReady.collectAsState()
    val scope=rememberCoroutineScope()
    var testing by remember{mutableStateOf(false)}
    var result by remember{mutableStateOf<LinkCalibration?>(null)}
    var testMessage by remember{mutableStateOf("")}
    var multipath by remember{mutableStateOf("Checking")}
    LaunchedEffect(Unit){
        withContext(Dispatchers.IO){AdaptiveLivePolicy.refreshSnapshot(context.applicationContext)}
        multipath=withContext(Dispatchers.IO){MultipathCapability.status()}
    }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(14.dp)){
        Card(shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)){
            Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("Android policy status",style=MaterialTheme.typography.titleMedium)
                Text("Data Saver: "+(devicePolicy?.dataSaver?.label?:"Unknown"))
                Text("Battery Saver: "+when(devicePolicy?.batterySaver){true->"On";false->"Off";null->"Unknown"})
                Text("Power: "+(devicePolicy?.powerLabel?:"Unknown"))
                Text("Thermal status: "+(devicePolicy?.thermalStatus?.toString()?:"Unknown"))
                Text("Usage Access: "+when(devicePolicy?.usageAllowed){true->"Granted";false->"Required";null->"Unknown"})
                Text("Charging does not disable Data Saver. Routing changes require independent permission and policy checks.",style=MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick={scope.launch{withContext(Dispatchers.IO){AdaptiveLivePolicy.refreshSnapshot(context.applicationContext)}}},modifier=Modifier.fillMaxWidth()){Text("Refresh policy status")}
            }
        }
        Card(shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)){
            Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text("Native network capabilities",style=MaterialTheme.typography.titleMedium)
                Text(if(singleLink!=SingleLink.NONE)"$linkLabel-only mode uses normal Android routing and passive diagnostics." else if(active)"Rust planning engine • Automatic link optimisation" else "Rust planning engine starts with NShield",style=MaterialTheme.typography.bodySmall)
                for(name in listOf("NETWORK_FACTORY","MANAGE_TEST_NETWORKS","CREATE_APP_SPECIFIC_NETWORK")){
                    val grant=state?.grants?.firstOrNull{it.name==name}?.granted
                    ShizukuDiagnosticRow(when(name){"NETWORK_FACTORY"->"Network factory";"MANAGE_TEST_NETWORKS"->"Test networks";else->"App-specific network"},when(grant){true->"GRANTED";false->"DENIED";null->"UNKNOWN"},grant==true)
                }
                Text("MPTCP: "+multipath,style=MaterialTheme.typography.bodySmall)
                Text("No VPN or tunnel. Android routes third-party apps per UID; supported N2K02 apps can independently use NetworkCore request-level acceleration. A single third-party stream is not bonded.",style=MaterialTheme.typography.bodySmall)
                Text("Test-network or socket access does not establish a virtual default Wi-Fi or a bonded connection.",style=MaterialTheme.typography.bodySmall)
            }
        }
        if(singleLink!=SingleLink.NONE)Card(shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)){
            Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text("$linkLabel parallel diagnostic",style=MaterialTheme.typography.titleMedium)
                Text(if(mobileOnly)"Compare one connection with two concurrent requests over mobile data. About 4 MiB plus overhead, only when you tap. Carrier charges may apply. This measures NShield's own transfers, not acceleration of other apps." else "Compare one connection with two concurrent requests over the same unmetered Wi-Fi. About 4 MiB total, only when you tap. This measures NShield's own test transfers, not acceleration of other apps.",style=MaterialTheme.typography.bodySmall)
                Button(enabled=desired&&!active&&!testing&&!busy,onClick={
                    testing=true;wifiResult=null;testMessage=""
                    scope.launch{
                        try{
                            wifiResult=if(mobileOnly)ParallelLinkProbe.runMobile(context.applicationContext) else ParallelLinkProbe.runWifi(context.applicationContext)
                            testMessage=if(wifiResult==null)"Test incomplete or protected by network, device or session safety policy." else "Measured equal-payload test completed."
                        }catch(e:CancellationException){throw e}
                        catch(_:Exception){testMessage="$linkLabel parallel test failed."}
                        finally{testing=false}
                    }
                },modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text(if(testing)"Testing $linkLabel…" else "Test $linkLabel parallel requests")}
                wifiResult?.let{r->
                    fun rate(k:Int)=String.format(java.util.Locale.ROOT,"%.1f Mbps",k/1000.0)
                    Text("Single connection: "+rate(r.solo.kbps))
                    Text("Two concurrent requests: "+rate(r.combinedKbps),style=MaterialTheme.typography.titleLarge)
                    Text("Measured overlapping reads: "+r.overlapMs+" ms")
                    Text(if(r.workers==2)"Two requests improved this measured transfer." else "One connection was the safer measured choice.",style=MaterialTheme.typography.bodyMedium)
                }
                if(testMessage.isNotEmpty())Text(testMessage,style=MaterialTheme.typography.bodySmall)
                Text(if(mobileOnly)"Mobile data tests are explicit and bounded; no background test traffic." else "Updates may offer actual Wi-Fi parallel downloads for supported verified APK transfers.",style=MaterialTheme.typography.bodySmall)
            }
        }else Card(shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)){
            Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text("Parallel link calibration",style=MaterialTheme.typography.titleMedium)
                Text(autoCalibration,style=MaterialTheme.typography.bodyMedium)
                Text("The adaptive engine requests calibration only when measured directional capacity is missing and routing, device policy and both links are verified. Optional tests also defer during heavy observed application traffic or resource pressure and stop if device policy becomes unsafe. Up to 4 automatic attempts per 24 hours, at least 15 minutes apart; about 6.5 MiB payload each, up to 4 MiB mobile plus overhead. Manual test remains available.",style=MaterialTheme.typography.bodySmall)
                FilledTonalButton(enabled=active&&wifiReady&&mobileReady&&!testing&&!busy,onClick={
                    testing=true;result=null;testMessage=""
                    scope.launch{
                        try{
                            result=ParallelLinkProbe.run(context.applicationContext)
                            testMessage=if(result==null)"Test incomplete — keep both networks connected and retry." else "Calibration measured. The adaptive engine can use recent evidence on the same networks."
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
                    Text("Shared-window contribution: Wi-Fi "+rate(r.parallel.wifiContributionKbps)+" / mobile "+rate(r.parallel.mobileContributionKbps),style=MaterialTheme.typography.bodySmall)
                    val gain=r.parallelGainPercent
                    if(gain.isFinite()){
                        Text(String.format(java.util.Locale.ROOT,"Equal-payload change vs fastest solo link: %+.1f%%",gain),style=MaterialTheme.typography.bodyMedium)
                        Text(if(gain>=15)"Parallel requests helped this test." else "No material parallel gain in this test; favour useful single-link transfers.",style=MaterialTheme.typography.bodySmall)
                    }
                    r.uploadRates()?.let{rates->Text("Acknowledged upload: Wi-Fi "+rate(rates[0])+" / mobile "+rate(rates[1]))}
                    Text("Overlapping read windows: "+r.parallel.overlapMs+" ms. Independent HTTPS transfers, not proof of single-app bonding.",style=MaterialTheme.typography.bodySmall)
                }
                if(testMessage.isNotEmpty())Text(testMessage,style=MaterialTheme.typography.bodySmall)
            }
        }
    }
}
