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
import dev.n2k02.theme.N2K02SettingsDivider
import androidx.core.view.WindowCompat
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
    override fun onResume() { super.onResume(); LiveUpdater.onResume(this); AdaptiveLivePolicy.refreshSnapshot(this); ShieldRun.request(this,foreground=true) }

    @OptIn(ExperimentalMaterial3Api::class,ExperimentalMaterial3ExpressiveApi::class)
    @Composable private fun Screen(){
        var page by rememberSaveable{mutableStateOf("Home")}
        val routing=remember{SystemRouting(this@MainActivity)}
        val prefs=remember{getSharedPreferences("shield",MODE_PRIVATE)}
        var excluded by remember{mutableStateOf(AppSelection.sanitize(prefs.getStringSet("excludedApps",Exclusions.DEFAULT)?:Exclusions.DEFAULT,packageName))}
        var permission by remember{mutableStateOf<PrivilegeState?>(null)}
        var refresh by remember{mutableIntStateOf(0)}
        var busy by remember{mutableStateOf(false)}
        var detailsExpanded by rememberSaveable{mutableStateOf(false)}
        var pending by remember{mutableStateOf(routing.pending)}
        val scope=rememberCoroutineScope()
        val desiredEnabled by ShieldRun.enabled.collectAsState()
        val cellularMode by ShieldState.cellularMode.collectAsState()
        val singleLink by ShieldState.singleLink.collectAsState()
        var wifiOnlyReading by remember { mutableStateOf<WifiOnlyReading?>(null) }
        val resumePending by ShieldRun.pending.collectAsState()
        val devicePolicy by AdaptiveLivePolicy.policySnapshot.collectAsState()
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
                permission=withContext(Dispatchers.IO){PrivilegeAudit.snapshot(this@MainActivity,includeGrants=page=="Network diagnostics")}
                if(page=="Shizuku"||page=="Network diagnostics")while(true){
                    delay(15_000);permission=withContext(Dispatchers.IO){PrivilegeAudit.snapshot(this@MainActivity,includeGrants=page=="Network diagnostics")}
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
                        delay(if(desiredEnabled)1500 else 5000)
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
                    Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState())){
                        Text("Turn NShield OFF and restore routing before manually installing an update.",
                            Modifier.padding(horizontal=16.dp,vertical=8.dp),style=MaterialTheme.typography.bodySmall,
                            color=MaterialTheme.colorScheme.onSurfaceVariant)
                        N2K02UpdateScreen(controller=LiveUpdater.controller,installGuard=LiveUpdater.installGuard,modifier=Modifier.fillMaxWidth(),experimentalEnabled=experimental,onExperimentalEnabledChange=LiveUpdater::setExperimentalEnabled)
                    }
                }
                "App connections"->AppConnectionsPage(excluded,editable=!needsStop&&!busy,onToggle={pkg,enabled->
                    if(!needsStop&&!busy){
                        val updated=AppSelection.sanitize(if(enabled)excluded-pkg else excluded+pkg,packageName)
                        if(prefs.edit().putStringSet("excludedApps",updated).commit())excluded=updated
                        else ShieldState.notice.value="Could not save app selection."
                    }
                },modifier=Modifier.padding(pad))
                else->Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=16.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(16.dp)){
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
                            val changing=busy||status in setOf("Starting native routing","Checking Android routing","Stopping system routing","Restoring original routing")
                            val headline=when {
                                busy&&needsStop -> "Stopping…"
                                pending&&!active -> "Restore required"
                                !desiredEnabled -> "Accelerator off"
                                mobileSingle -> "Mobile only · normal routing"
                                wifiSingle -> if(shownWifi)"Wi-Fi only · normal routing" else "Waiting for Wi-Fi"
                                active&&status=="System routing active"&&activity.bothObserved -> "Traffic on both connections"
                                active&&status=="System routing active"&&both -> "Both connections available"
                                needsStop -> status
                                else -> resumePending.ifBlank{"Waiting to resume safely"}
                            }
                            Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainer)){
                                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                                        Icon(Icons.Rounded.PowerSettingsNew,null,tint=MaterialTheme.colorScheme.primary,modifier=Modifier.size(28.dp))
                                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
                                            Text("Internet accelerator",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
                                            Text(if(desiredEnabled)"ON" else "OFF",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        // Real Material 3 switch; checked is persistent user intent, never inferred from traffic.
                                        Switch(checked=desiredEnabled,onCheckedChange={enabled->if(enabled)startNative()else stop()},
                                            enabled=HomePowerPolicy.canToggle(changing,desiredEnabled,needsStop),
                                            modifier=Modifier.semantics{contentDescription="Accelerator power"})
                                    }
                                    HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
                                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                        Icon(if(active)Icons.Rounded.CheckCircle else Icons.Rounded.Info,null,modifier=Modifier.size(18.dp),
                                            tint=if(active)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(headline,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
                                    }
                                    // Setup remains visible and actionable independently of the connection mode.
                                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                        StatusPill(if(ready)"Shizuku ready" else "Shizuku setup",ready)
                                        Spacer(Modifier.weight(1f))
                                        if(!ready&&!single)TextButton(onClick={page="Shizuku"},enabled=!busy){Text("Set up")}
                                    }
                                    if(desiredEnabled&&!active&&!single&&devicePolicy?.dataSaver?.let{it==DataSaverState.RESTRICTED||it==DataSaverState.EXEMPT}==true){
                                        Text("Android Data Saver is on independently of charging or Battery Saver. Check Android data settings if you want to resume dual-link routing.",
                                            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                        OutlinedButton(onClick={
                                            runCatching{startActivity(Intent(android.provider.Settings.ACTION_DATA_USAGE_SETTINGS))}
                                                .recoverCatching{startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))}
                                        },enabled=!busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text("Open Android data settings")}
                                    }
                                    if(!single&&permission?.usageGranted==false){
                                        Text("Usage Access is required to protect foreground apps before routing changes.",
                                            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                        OutlinedButton(onClick={
                                            val opened=runCatching{startActivity(Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS))}.isSuccess
                                            if(!opened)page="Shizuku"
                                        },enabled=!busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text("Allow Usage Access")}
                                    }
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
                                    Text("System routing · No VPN",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            HomeHeading("Live traffic")
                            Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)){
                                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(16.dp)){
                                        HomeTrafficMetric("Download",Icons.Rounded.ArrowDownward,rates?.first,Modifier.weight(1f))
                                        HomeTrafficMetric("Upload",Icons.Rounded.ArrowUpward,rates?.second,Modifier.weight(1f))
                                    }
                                    Text("Observed device traffic · not a bandwidth test",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            HomeHeading("Connections")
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
                            HomeHeading("Features")
                            SettingsGroup{
                                SettingsTile(Icons.Rounded.Apps,"App connections","Manage which apps use supported routing",{page="App connections"})
                                N2K02SettingsDivider()
                                SettingsTile(Icons.Rounded.Speed,"Network diagnostics","Link tests and routing evidence",{page="Network diagnostics"})
                            }
                            if(active){
                                Surface(shape=RoundedCornerShape(20.dp),color=MaterialTheme.colorScheme.surfaceContainerLow){
                                    Column{
                                        TextButton(onClick={detailsExpanded=!detailsExpanded},modifier=Modifier.fillMaxWidth()){
                                            Text("Routing details",Modifier.weight(1f))
                                            Icon(if(detailsExpanded)Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,null)
                                        }
                                        if(detailsExpanded){
                                            StatusTile("Internet",health,health.contains("reachable",true))
                                            StatusTile("Traffic",activity.label,activity.bothObserved)
                                            StatusTile("Allocation",allocation,permission?.usageGranted==true)
                                            if(permission?.usageGranted==false)TextButton(onClick={page="Shizuku"}){Text("Enable adaptive allocation")}
                                            when(audit){
                                                RoutingAuditResult.CELLULAR->StatusTile("Routing","Android cellular preference verified",true)
                                                RoutingAuditResult.FALLBACK->StatusTile("Routing","Android reports a fallback route",false)
                                                RoutingAuditResult.UNAVAILABLE->StatusTile("Routing","Android route verification unavailable",false)
                                                else->{}
                                            }
                                        }
                                    }
                                }
                            }
                            Text(if(mobileSingle)"Mobile data only: normal Android routing. Parallel tests may use mobile data."
                                else if(wifiSingle)"Wi-Fi only: normal Android routing. Parallel downloads depend on server support."
                                else cellularMode.explanation+" · Supported apps can be distributed between links; mobile charges may apply.",
                                Modifier.padding(horizontal=4.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
