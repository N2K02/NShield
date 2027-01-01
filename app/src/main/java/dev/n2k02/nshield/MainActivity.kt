package dev.n2k02.nshield

import android.content.Intent
import android.app.Activity
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import dev.n2k02.theme.N2K02Theme
import dev.n2k02.updater.N2K02UpdatePage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private suspend fun stopShieldAndRestore():Boolean {
        ShieldState.log("Stop requested")
        val routing=SystemRouting(this)
        // Native service onDestroy cancels its session and restores its own journal.
        stopService(Intent(this,EmbeddedRelayService::class.java))
        stopService(Intent(this,BondingLabService::class.java))
        val nativeStopped=stopService(Intent(this,NativeRoutingService::class.java))
        if(!nativeStopped&&!ShieldState.nativeActive.value&&!ShieldState.bondingLabActive.value&&!ShieldState.embeddedRelayActive.value){
            // Recover a stale startup status if Android has no corresponding service.
            ShieldState.status.value="Stopped"
        }
        val settled=kotlinx.coroutines.withTimeoutOrNull(12_000){
            while(ShieldState.embeddedRelayActive.value||ShieldState.bondingLabActive.value||!StopPolicy.canRestore(ShieldState.nativeActive.value,ShieldState.status.value))delay(100)
            true
        }?:false
        if(!settled){
            ShieldState.notice.value="Stop still in progress. Retry Stop if necessary."
            ShieldState.log("Stop pending: service cleanup not confirmed")
            return false
        }
        if(routing.pending){
            val result=withContext(Dispatchers.IO){routing.restore()}
            ShieldState.log(result)
            if(routing.pending){ShieldState.notice.value=result;return false}
        }
        val complete=StopPolicy.completed(ShieldState.status.value,ShieldState.nativeActive.value,routing.pending)
        if(complete){
            ShieldState.notice.value="NShield stopped. Original routing restored."
            ShieldState.log("Stop complete: no active NShield service or saved policy")
        }
        return complete
    }
    private fun startNative(){
        if(ShieldState.status.value!="Stopped"||ShieldState.embeddedRelayActive.value||ShieldState.bondingLabActive.value||SystemRouting(this).pending)return
        if(!SystemRouting(this).permitted||!PrivilegeAudit.authorized()){
            ShieldState.notice.value=PrivilegeAudit.snapshot(this).detail;return
        }
        ShieldState.status.value="Starting native routing"
        try{startForegroundService(Intent(this,NativeRoutingService::class.java).setAction("automatic"))}
        catch(e:Exception){ShieldState.status.value="Stopped";ShieldState.notice.value="Could not start system accelerator"}
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LiveUpdater.init(this)
        setContent { N2K02Theme { Screen() } }
    }
    override fun onResume() { super.onResume(); LiveUpdater.onResume(this) }

    @OptIn(ExperimentalMaterial3Api::class,ExperimentalMaterial3ExpressiveApi::class)
    @Composable private fun Screen(){
        var page by rememberSaveable{mutableStateOf("Home")}
        val routing=remember{SystemRouting(this@MainActivity)}
        val prefs=remember{getSharedPreferences("shield",MODE_PRIVATE)}
        var excluded by remember{mutableStateOf(AppSelection.sanitize(prefs.getStringSet("excludedApps",Exclusions.DEFAULT)?:Exclusions.DEFAULT,packageName))}
        var permission by remember{mutableStateOf<PrivilegeState?>(null)}
        var refresh by remember{mutableIntStateOf(0)}
        var busy by remember{mutableStateOf(false)}
        var pending by remember{mutableStateOf(routing.pending)}
        val scope=rememberCoroutineScope()
        val status by ShieldState.status.collectAsState()
        val active by ShieldState.nativeActive.collectAsState()
        val labActive by ShieldState.bondingLabActive.collectAsState()
        val relayActive by ShieldState.embeddedRelayActive.collectAsState()
        val relayStatus by ShieldState.embeddedRelayStatus.collectAsState()
        val relayProfile by ShieldState.embeddedRelayProfile.collectAsState()
        val wifi by ShieldState.wifiReady.collectAsState()
        val mobile by ShieldState.mobileReady.collectAsState()
        val wt by ShieldState.nativeWifi.collectAsState()
        val mt by ShieldState.nativeMobile.collectAsState()
        val activity by ShieldState.linkActivity.collectAsState()
        val health by ShieldState.internetHealth.collectAsState()
        val notice by ShieldState.notice.collectAsState()
        val audit by ShieldState.frameworkAudit.collectAsState()
        val ready=permission?.ready==true
        val paired=BondingPreferences.load(this@MainActivity)
        val bondingApproved=BondingPreferences.internetApproved(this@MainActivity)
        val automaticBonding=paired!=null&&bondingApproved&&android.os.Build.VERSION.SDK_INT>=29
        var pendingBonding by remember{mutableStateOf<BondingConfig?>(null)}
        val vpnConsent=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
            val config=pendingBonding;pendingBonding=null
            if(result.resultCode==Activity.RESULT_OK&&config!=null){
                if(!BondingLaunch.start(this@MainActivity,config,true))ShieldState.notice.value="Could not start bonding."
            }
        }
        val needsStop=relayActive||labActive||StopPolicy.needsStop(status,active,pending)
        val snackbar=remember{SnackbarHostState()}
        LaunchedEffect(status,active){pending=routing.pending}
        LaunchedEffect(Unit){if(page=="Permissions")page="Shizuku" else if(page=="Excluded apps")page="App connections"}
        LaunchedEffect(Unit){
            if(routing.pending&&StopPolicy.canRestore(ShieldState.nativeActive.value,ShieldState.status.value)){
                busy=true
                try{val result=withContext(Dispatchers.IO){routing.restore()};pending=routing.pending;ShieldState.log(result);ShieldState.notice.value=result}
                finally{busy=false}
            }
        }
        LaunchedEffect(notice){if(notice.isNotEmpty()){snackbar.showSnackbar(notice);if(ShieldState.notice.value==notice)ShieldState.notice.value=""}}
        DisposableEffect(Unit){
            val handler=android.os.Handler(android.os.Looper.getMainLooper())
            val received=rikka.shizuku.Shizuku.OnBinderReceivedListener{handler.post{refresh++}}
            val dead=rikka.shizuku.Shizuku.OnBinderDeadListener{handler.post{refresh++}}
            val result=rikka.shizuku.Shizuku.OnRequestPermissionResultListener{code,_->if(code==710)handler.post{refresh++}}
            rikka.shizuku.Shizuku.addBinderReceivedListenerSticky(received)
            rikka.shizuku.Shizuku.addBinderDeadListener(dead)
            rikka.shizuku.Shizuku.addRequestPermissionResultListener(result)
            onDispose{
                rikka.shizuku.Shizuku.removeBinderReceivedListener(received)
                rikka.shizuku.Shizuku.removeBinderDeadListener(dead)
                rikka.shizuku.Shizuku.removeRequestPermissionResultListener(result)
                handler.removeCallbacksAndMessages(null)
            }
        }
        LaunchedEffect(page,refresh){
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED){
                permission=withContext(Dispatchers.IO){PrivilegeAudit.snapshot(this@MainActivity)}
                if(page=="Shizuku"||page=="Network diagnostics")while(true){
                    delay(3000);permission=withContext(Dispatchers.IO){PrivilegeAudit.snapshot(this@MainActivity)}
                }
            }
        }
        fun stop(quit:Boolean=false){
            if(busy)return
            scope.launch{
                busy=true
                try{val done=stopShieldAndRestore();pending=routing.pending
                    if(quit&&done){LiveUpdater.controller.cancel();finishAndRemoveTask()}
                }catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(e:Exception){ShieldState.notice.value="Stop failed: "+e.javaClass.simpleName}
                finally{busy=false}
            }
        }
        fun startAutomatic(){
            when(AcceleratorMode.choose(true,BondingLaunch.existingVpn(this@MainActivity),paired!=null,bondingApproved,android.os.Build.VERSION.SDK_INT>=29,ready)){
                                            AcceleratorMode.Choice.BLOCKED->ShieldState.notice.value="Stop the existing VPN first."
                                            AcceleratorMode.Choice.SYSTEM->startNative()
                                            AcceleratorMode.Choice.RELAY->{if(!RelayLaunch.start(this@MainActivity))ShieldState.notice.value="Relay cannot start. Check setup."}
                                            AcceleratorMode.Choice.BONDING->paired?.let{c->
                                                val intent=VpnService.prepare(this@MainActivity)
                                                if(intent==null){if(!BondingLaunch.start(this@MainActivity,c,true))ShieldState.notice.value="Could not start bonding."}
                                                else{pendingBonding=c;vpnConsent.launch(intent)}
                                            }
                                        }
        }
        val localConsent=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){granted->
            if(!granted)ShieldState.notice.value="Local relay discovery requires local network permission. Remote connections may still work."
            startAutomatic()
        }
        androidx.activity.compose.BackHandler(page!="Home"){page=if(page=="Settings")"Home" else "Settings"}
        Scaffold(snackbarHost={SnackbarHost(snackbar)},
            topBar={TopAppBar(title={Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Icon(when(page){"Home"->Icons.Rounded.Home;"App connections"->Icons.Rounded.Apps;"Shizuku"->Icons.Rounded.SettingsInputAntenna;"Network diagnostics"->Icons.Rounded.Speed;"Bonding lab"->Icons.Rounded.Speed;"Relay server"->Icons.Rounded.Share;"Updates"->Icons.Rounded.SystemUpdate;else->Icons.Rounded.Settings},null)
                Spacer(Modifier.width(8.dp));Text(page,modifier=Modifier.weight(1f),maxLines=1)
                Icon(painterResource(R.drawable.ic_accelerator_notification),null,modifier=Modifier.size(24.dp));Spacer(Modifier.width(4.dp));Text("NShield")
            }})},
            bottomBar={NavigationBar{
                NavigationBarItem(page=="Home",{page="Home"},{Icon(Icons.Rounded.Home,null)},label={Text("Home")})
                NavigationBarItem(page!="Home",{page="Settings"},{Icon(Icons.Rounded.Settings,null)},label={Text("Settings")})
                NavigationBarItem(false,{stop(true)},{Icon(Icons.Rounded.PowerSettingsNew,null)},label={Text("Quit")},enabled=!busy)
            }}
        ){pad->
            when(page){
                "Updates"->{
                    val experimental by LiveUpdater.experimentalEnabled.collectAsState()
                    N2K02UpdatePage(controller=LiveUpdater.controller,installGuard=LiveUpdater.installGuard,modifier=Modifier.padding(pad),experimentalEnabled=experimental,onExperimentalEnabledChange=LiveUpdater::setExperimentalEnabled)
                }
                "App connections"->AppConnectionsPage(excluded,editable=!needsStop&&!busy,onToggle={pkg,enabled->
                    if(!needsStop&&!busy){
                        val updated=AppSelection.sanitize(if(enabled)excluded-pkg else excluded+pkg,packageName)
                        if(prefs.edit().putStringSet("excludedApps",updated).commit())excluded=updated
                        else ShieldState.notice.value="Could not save app selection."
                    }
                },modifier=Modifier.padding(pad))
                else->Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                    when(page){
                        "Settings"->{
                            SettingsGroup{
                                SettingsTile(Icons.Rounded.Apps,"App connections","${excluded.size} opted out",{page="App connections"})
                                SettingsTile(Icons.Rounded.SettingsInputAntenna,"Shizuku",if(ready)"Ready" else permission?.title?:"Checking",{page="Shizuku"})
                                SettingsTile(Icons.Rounded.Share,"Relay server",if(relayActive)relayStatus else "Starts automatically with nShield",{page="Relay server"})
                                SettingsTile(Icons.Rounded.Speed,"Bonding lab","Optional one-time relay setup",{page="Bonding lab"})
                                SettingsTile(Icons.Rounded.Speed,"Network diagnostics","Native capabilities and parallel link calibration",{page="Network diagnostics"})
                                SettingsTile(Icons.Rounded.SystemUpdate,"Updates","Check for new versions",{page="Updates"})
                            }
                        }
                        "Network diagnostics"->NetworkDiagnosticsPage(permission,busy)
                        "Bonding lab"->BondingLabPage(editable=!needsStop&&!busy,onStop={stop()})
                        "Relay server"->EmbeddedRelayPage(editable=!needsStop&&!busy,onStop={stop()})
                        "Shizuku"->{
                            ShizukuSettingsPage(permission,busy,
                                onRefresh={refresh++},
                                onAuthorize={runCatching{PrivilegeAudit.request()};refresh++},
                                onGrant={scope.launch{
                                    busy=true
                                    try{val granted=PrivilegeAudit.grant(this@MainActivity);ShieldState.notice.value=if(granted)"Permission granted" else "Permission grant failed";refresh++}
                                    finally{busy=false}
                                }})
                        }
                        else->{
                            val both=wifi&&mobile
                            val rates=TrafficMetrics.combined(wt,mt)
                            Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(30.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.primaryContainer)){
                                Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                                        Icon(painterResource(R.drawable.ic_accelerator_notification),null,modifier=Modifier.size(36.dp))
                                        Spacer(Modifier.weight(1f))
                                        StatusPill(if(automaticBonding)"Relay paired" else if(ready)"Shizuku ready" else if(NativeCore.available)"Relay available" else "Setup required",automaticBonding||ready||NativeCore.available)
                                    }
                                    Text("Internet accelerator",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)
                                    Text(when{busy&&needsStop->"Stopping…";pending&&!active->"Restore required";active&&status=="System routing active"&&activity.bothObserved->"Traffic on both connections";active&&status=="System routing active"&&both->"Both connections available";needsStop->status;else->"Ready to connect"},style=MaterialTheme.typography.titleMedium)
                                    Text(rates?.let{TrafficMetrics.speed(it.first)}?:"— Mbps",style=MaterialTheme.typography.displaySmall,fontWeight=FontWeight.Bold)
                                    Text("Download • observed device traffic",style=MaterialTheme.typography.labelMedium)
                                    Text("Upload  "+(rates?.let{TrafficMetrics.speed(it.second)}?:"— Mbps"),style=MaterialTheme.typography.titleMedium)
                                    Button(onClick={
                                        if(needsStop)stop()
                                        else if(!RelayDiscovery.permitted(this@MainActivity))localConsent.launch(RelayDiscovery.PERMISSION)
                                        else startAutomatic()
                                    },enabled=!busy&&pendingBonding==null&&(needsStop||automaticBonding||NativeCore.available&&permission!=null),modifier=Modifier.fillMaxWidth().heightIn(min=56.dp),shape=RoundedCornerShape(30.dp)){
                                        Icon(if(needsStop)Icons.Rounded.Stop else Icons.Rounded.PowerSettingsNew,null)
                                        Spacer(Modifier.width(8.dp));Text(if(busy&&needsStop)"Stopping…" else if(pending&&!active)"Restore" else if(needsStop)"Stop" else "Start")
                                    }
                                    Text(if(relayActive&&active)"Native accelerator + private relay" else if(relayActive)"Private relay server • No VPN" else if(labActive)when(status){"Multipath QUIC active","Multipath QUIC recovering"->"Multipath QUIC • VPN";"IPv4 bonding active"->"IPv4 bonding • VPN";else->"Private bonding lab • VPN"} else if(automaticBonding)"Automatic relay bonding" else if(ready)"Automatic system routing + relay" else "Automatic private relay • No VPN",style=MaterialTheme.typography.bodyMedium)
                                    if(relayActive){
                                        Text(relayStatus,style=MaterialTheme.typography.bodySmall)
                                        FilledTonalButton(onClick={page="Relay server"},enabled=relayProfile!=null,modifier=Modifier.fillMaxWidth()){Text("Pair another device")}
                                    }
                                }
                            }
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                LinkTile("Wi-Fi",Icons.Rounded.Wifi,wifi,0.0,0,Modifier.weight(1f),wt,true)
                                LinkTile("Mobile",Icons.Rounded.SignalCellularAlt,mobile,0.0,0,Modifier.weight(1f),mt,true)
                            }
                            if(active)SettingsGroup{
                                StatusTile("Internet",health,health.contains("reachable",true))
                                StatusTile("Traffic",activity.label,activity.bothObserved)
                                when(audit){
                                    RoutingAuditResult.CELLULAR->StatusTile("Routing","Android cellular preference verified",true)
                                    RoutingAuditResult.FALLBACK->StatusTile("Routing","Android reports a fallback route",false)
                                    RoutingAuditResult.UNAVAILABLE->StatusTile("Routing","Android route verification unavailable",false)
                                    else->{}
                                }
                            }
                            Text("Automatically distributes supported apps between Wi-Fi and mobile data. Mobile data charges may apply.",Modifier.padding(horizontal=8.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
