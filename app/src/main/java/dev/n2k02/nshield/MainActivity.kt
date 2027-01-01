package dev.n2k02.nshield

import android.content.Intent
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
import dev.n2k02.theme.N2K02DashboardTheme
import dev.n2k02.theme.N2K02DashboardToggle
import dev.n2k02.theme.N2K02SettingsDivider
import androidx.core.view.WindowCompat
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import dev.n2k02.updater.N2K02UpdateScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private suspend fun stopShieldAndRestore():Boolean {
        ShieldState.log("Stop requested")
        val routing=SystemRouting(this)
        // Native service onDestroy cancels its session and restores its own journal.
        val nativeStopped=stopService(Intent(this,NativeRoutingService::class.java))
        if(!nativeStopped&&!ShieldState.nativeActive.value){
            // Recover a stale startup status if Android has no corresponding service.
            ShieldState.status.value="Stopped"
        }
        val settled=kotlinx.coroutines.withTimeoutOrNull(12_000){
            while(!StopPolicy.canRestore(ShieldState.nativeActive.value,ShieldState.status.value))delay(100)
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
        if(ShieldRun.set(this,true))ShieldRun.request(this,foreground=true)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LegacyTransportCleanup.start(applicationContext)
        ShieldRun.init(this)
        LiveUpdater.init(this)
        setContent { N2K02Theme { N2K02DashboardTheme {
            val light=MaterialTheme.colorScheme.background.luminance()>0.5f
            SideEffect {
                WindowCompat.getInsetsController(window,window.decorView).apply {
                    isAppearanceLightStatusBars=light
                    isAppearanceLightNavigationBars=light
                }
            }
            Screen()
        } } }
    }
    override fun onResume() { super.onResume(); LiveUpdater.onResume(this); ShieldRun.request(this,foreground=true) }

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
        val desiredEnabled by ShieldRun.enabled.collectAsState()
        val cellularMode by ShieldState.cellularMode.collectAsState()
        val singleLink by ShieldState.singleLink.collectAsState()
        var wifiOnlyReading by remember { mutableStateOf<WifiOnlyReading?>(null) }
        val resumePending by ShieldRun.pending.collectAsState()
        val status by ShieldState.status.collectAsState()
        val active by ShieldState.nativeActive.collectAsState()
        val wifi by ShieldState.wifiReady.collectAsState()
        val mobile by ShieldState.mobileReady.collectAsState()
        val wt by ShieldState.nativeWifi.collectAsState()
        val mt by ShieldState.nativeMobile.collectAsState()
        val activity by ShieldState.linkActivity.collectAsState()
        val health by ShieldState.internetHealth.collectAsState()
        val allocation by ShieldState.allocationStatus.collectAsState()
        val notice by ShieldState.notice.collectAsState()
        val audit by ShieldState.frameworkAudit.collectAsState()
        val ready=permission?.ready==true
        val needsStop=StopPolicy.needsStop(status,active,pending)
        val snackbar=remember{SnackbarHostState()}
        LaunchedEffect(status,active){pending=routing.pending}
        LaunchedEffect(Unit){if(page=="Permissions")page="Shizuku" else if(page=="Excluded apps")page="App connections" else if(page !in setOf("Home","Settings","Shizuku","App connections","Network diagnostics","Updates"))page="Home"}
        LaunchedEffect(Unit){
            if(!ShieldRun.enabled.value&&routing.pending&&StopPolicy.canRestore(ShieldState.nativeActive.value,ShieldState.status.value)){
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
        LaunchedEffect(Unit){
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED){
                while(true){
                    if(ShieldRun.enabled.value)ShieldRun.request(this@MainActivity)
                    else withContext(Dispatchers.IO){CellularAvailability.refresh(this@MainActivity)}
                    delay(15_000)
                }
            }
        }
        LaunchedEffect(cellularMode,singleLink,desiredEnabled,active,pending,page){
            wifiOnlyReading=null
            if((singleLink!=SingleLink.NONE||!cellularMode.dualEligible)&&!active&&!pending&&page=="Home"){
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED){
                    val meter=WifiOnlyMeter(singleLink==SingleLink.MOBILE)
                    try{while(true){
                        wifiOnlyReading=withContext(Dispatchers.IO){meter.read(this@MainActivity)}
                        delay(1500)
                    }}finally{wifiOnlyReading=null}
                }
            }
        }
        fun stop(quit:Boolean=false){
            ShieldRun.set(this@MainActivity,false)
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
        androidx.activity.compose.BackHandler(page!="Home"){page=if(page=="Settings")"Home" else "Settings"}
        Scaffold(snackbarHost={SnackbarHost(snackbar)},
            topBar={TopAppBar(title={Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Icon(when(page){"Home"->Icons.Rounded.Home;"App connections"->Icons.Rounded.Apps;"Shizuku"->Icons.Rounded.SettingsInputAntenna;"Network diagnostics"->Icons.Rounded.Speed;"Updates"->Icons.Rounded.SystemUpdate;else->Icons.Rounded.Settings},null)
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
                    val installing by LiveUpdater.controller.autoInstallRunning.collectAsState()
                    Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState())){
                        Text("Automatic updates require restored, safely idle routing. Active or uncertain sessions need manual installation after turning NShield OFF. A pending ON setting survives replacement.",
                            Modifier.padding(horizontal=16.dp,vertical=8.dp),style=MaterialTheme.typography.bodySmall,
                            color=MaterialTheme.colorScheme.onSurfaceVariant)
                        N2K02UpdateScreen(controller=LiveUpdater.controller,installGuard=LiveUpdater.installGuard,modifier=Modifier.fillMaxWidth(),experimentalEnabled=experimental,onExperimentalEnabledChange={ if(!installing)LiveUpdater.setExperimentalEnabled(it) })
                    }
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
                            SettingsGroup("Connections"){
                                SettingsTile(Icons.Rounded.Apps,"App connections","${excluded.size} opted out",{page="App connections"})
                                N2K02SettingsDivider()
                                SettingsTile(Icons.Rounded.SettingsInputAntenna,"Shizuku",if(ready)"Ready" else permission?.title?:"Checking",{page="Shizuku"})
                            }
                            SettingsGroup("Maintenance"){
                                SettingsTile(Icons.Rounded.Speed,"Network diagnostics","Native capabilities and parallel link calibration",{page="Network diagnostics"})
                                N2K02SettingsDivider()
                                SettingsTile(Icons.Rounded.SystemUpdate,"Updates","Check for new versions",{page="Updates"})
                            }
                        }
                        "Network diagnostics"->NetworkDiagnosticsPage(permission,busy)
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
                            val mobileSingle=singleLink==SingleLink.MOBILE&&!active&&!pending
                            val wifiSingle=singleLink==SingleLink.WIFI&&!active&&!pending
                            val single=wifiSingle||mobileSingle
                            val both=wifi&&mobile
                            val shownWifi=if(mobileSingle)false else if((wifiSingle||!cellularMode.dualEligible)&&!active)wifiOnlyReading?.validated==true else wifi
                            val shownWt=if(mobileSingle)null else if((wifiSingle||!cellularMode.dualEligible)&&!active)wifiOnlyReading?.traffic else wt
                            val shownMobile=if(mobileSingle)wifiOnlyReading?.validated==true else mobile
                            val shownMt=if(mobileSingle)wifiOnlyReading?.traffic else mt
                            val rates=TrafficMetrics.combined(shownWt,if(wifiSingle)null else shownMt)
                            Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(30.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainer)){
                                Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                                        Icon(painterResource(R.drawable.ic_accelerator_notification),null,modifier=Modifier.size(36.dp))
                                        Spacer(Modifier.weight(1f))
                                        if(mobileSingle)StatusPill("Mobile data only",shownMobile)
                                        else if(wifiSingle)StatusPill("Wi-Fi only",shownWifi)
                                        else StatusPill(if(ready)"Shizuku ready" else "Setup required",ready)
                                    }
                                    Text(if(mobileSingle)"Mobile data diagnostics" else if(wifiSingle)"Wi-Fi diagnostics" else "Internet accelerator",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)
                                    Text(when{busy&&needsStop->"Stopping…";pending&&!active->"Restore required";mobileSingle&&desiredEnabled->"Mobile data only • normal routing";mobileSingle->"Mobile data available";wifiSingle&&!active&&desiredEnabled->if(shownWifi)"Wi-Fi only • normal routing" else "Waiting for Wi-Fi • normal routing";wifiSingle&&!active->cellularMode.explanation;active&&status=="System routing active"&&activity.bothObserved->"Traffic on both connections";active&&status=="System routing active"&&both->"Both connections available";needsStop->status;desiredEnabled->resumePending.ifBlank{"Waiting to resume safely"};else->"Ready to connect"},style=MaterialTheme.typography.titleMedium)
                                    Text(rates?.let{TrafficMetrics.speed(it.first)}?:"— Mbps",style=MaterialTheme.typography.displaySmall,fontWeight=FontWeight.Bold)
                                    Text("Download • observed device traffic",style=MaterialTheme.typography.labelMedium)
                                    Text("Upload  "+(rates?.let{TrafficMetrics.speed(it.second)}?:"— Mbps"),style=MaterialTheme.typography.titleMedium)
                                    // Checked state is durable user intent, not a transient route/server status.
                                    val changing=busy||status in setOf("Starting native routing","Checking Android routing","Stopping system routing","Restoring original routing")
                                    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(20.dp),
                                        color=MaterialTheme.colorScheme.surfaceContainerHigh){
                                        Row(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=6.dp),
                                            verticalAlignment=Alignment.CenterVertically,
                                            horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                            Icon(Icons.Rounded.PowerSettingsNew,null,modifier=Modifier.size(24.dp))
                                            Column(Modifier.weight(1f)){
                                                Text("Accelerator power",style=MaterialTheme.typography.labelMedium)
                                                Text(if(desiredEnabled)"ON" else "OFF",style=MaterialTheme.typography.titleMedium,
                                                    fontWeight=FontWeight.Bold)
                                            }
                                            N2K02DashboardToggle(
                                                checked=desiredEnabled,
                                                onCheckedChange={enabled->if(enabled)startNative()else stop()},
                                                enabled=!changing&&(desiredEnabled||!needsStop),
                                                accessibilityLabel="Accelerator power",
                                            )
                                        }
                                    }
                                    // OFF remains visibly OFF when an owned failed restore needs explicit recovery.
                                    if(!desiredEnabled&&needsStop){
                                        OutlinedButton(onClick={stop()},enabled=!changing,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){
                                            Text(if(pending&&!active)"Restore original routing" else "Retry stop and restore")
                                        }
                                    }
                                    if(desiredEnabled&&!ready&&!single){
                                        Button(onClick={
                                            if(permission?.action==SetupAction.AUTHORIZE){runCatching{PrivilegeAudit.request()};refresh++}
                                            else page="Shizuku"
                                        },enabled=!busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){
                                            Text(if(permission?.action==SetupAction.AUTHORIZE)"Authorize Shizuku" else "Open Shizuku setup")
                                        }
                                    }
                                    Text(if(single)"Normal Android routing • no VPN" else "Automatic system routing • No VPN",style=MaterialTheme.typography.bodyMedium)
                                }
                            }
                            if(mobileSingle){
                                LinkTile("Mobile data (4G/5G)",Icons.Rounded.SignalCellularAlt,shownMobile,0.0,0,Modifier.fillMaxWidth(),shownMt,true)
                            }else if(wifiSingle){
                                LinkTile("Wi-Fi",Icons.Rounded.Wifi,shownWifi,0.0,0,Modifier.fillMaxWidth(),shownWt,true)
                            }else BoxWithConstraints(Modifier.fillMaxWidth()){
                                if(maxWidth<340.dp||LocalDensity.current.fontScale>1.2f)Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                                    LinkTile("Wi-Fi",Icons.Rounded.Wifi,shownWifi,0.0,0,Modifier.fillMaxWidth(),shownWt,true)
                                    LinkTile("Mobile data",Icons.Rounded.SignalCellularAlt,mobile,0.0,0,Modifier.fillMaxWidth(),mt,true)
                                }else Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                    LinkTile("Wi-Fi",Icons.Rounded.Wifi,shownWifi,0.0,0,Modifier.weight(1f),shownWt,true)
                                    LinkTile("Mobile data",Icons.Rounded.SignalCellularAlt,mobile,0.0,0,Modifier.weight(1f),mt,true)
                                }
                            }
                            if(active)SettingsGroup{
                                StatusTile("Internet",health,health.contains("reachable",true))
                                StatusTile("Traffic",activity.label,activity.bothObserved)
                                StatusTile("Allocation",allocation,permission?.usageGranted==true)
                                if(permission?.usageGranted==false)TextButton(onClick={page="Shizuku"}){Text("Enable adaptive allocation") }
                                when(audit){
                                    RoutingAuditResult.CELLULAR->StatusTile("Routing","Android cellular preference verified",true)
                                    RoutingAuditResult.FALLBACK->StatusTile("Routing","Android reports a fallback route",false)
                                    RoutingAuditResult.UNAVAILABLE->StatusTile("Routing","Android route verification unavailable",false)
                                    else->{}
                                }
                            }
                            Text(if(mobileSingle)"No Wi-Fi connection is requested. Mobile-only diagnostics observe normal traffic. Explicit parallel tests use mobile data and cannot create extra bandwidth."
                                else if(wifiSingle)"No cellular connection is requested. Wi-Fi-only diagnostics observe normal traffic; they do not create extra bandwidth. Updates may offer supported Wi-Fi parallel downloads."
                                else cellularMode.explanation+" • Automatically distributes supported apps between available links. Mobile data charges may apply.",
                                Modifier.padding(horizontal=8.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
