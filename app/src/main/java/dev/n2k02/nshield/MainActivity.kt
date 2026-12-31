package dev.n2k02.nshield

import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import android.net.VpnService
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import dev.n2k02.theme.N2K02Theme
import dev.n2k02.updater.N2K02UpdatePage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var forwardRequested=true
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    override fun onSaveInstanceState(outState:Bundle){outState.putBoolean("forwardRequested",forwardRequested);super.onSaveInstanceState(outState)}
    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) startShield()
    }
    private fun startShield() {
        if(ShieldState.status.value!="Stopped"||SystemRouting(this).pending||ShieldState.nativeActive.value||ShieldState.forwardActive.value)return
        val prefs=getSharedPreferences("shield",MODE_PRIVATE)
        if(!forwardRequested && prefs.getString("mode","DNS")=="APP_BLOCK" && Exclusions.blocked(prefs.getStringSet("blockedApps",emptySet())?:emptySet(),prefs.getStringSet("excludedApps",Exclusions.DEFAULT)?:Exclusions.DEFAULT,packageName).isEmpty()){
            ShieldState.log("Select apps in Settings before starting app blocking");return
        }
        ShieldState.status.value="Starting"
        try { startForegroundService(Intent(this,if(forwardRequested)ForwardVpnService::class.java else DnsVpnService::class.java).setAction("start")) }
        catch(e:Exception){ShieldState.status.value="Stopped";ShieldState.log("Start failed: "+e.javaClass.simpleName)}
    }
    private fun requestShield(forward:Boolean=false) {
        if(ShieldState.status.value!="Stopped"||ShieldState.nativeActive.value||ShieldState.forwardActive.value)return
        forwardRequested=forward
        if(forward && android.os.Build.VERSION.SDK_INT<29){ShieldState.log("Forwarding requires Android 10+");return}
        if(SystemRouting(this).pending){ShieldState.log("Restore system routing before starting VPN");return}
        if (!NativeCore.available) { ShieldState.log("Native engine unavailable"); return }
        val cm = getSystemService(ConnectivityManager::class.java)
        if (cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
            ShieldState.log("Another VPN is active; stop it before starting NShield")
            return
        }
        val intent = VpnService.prepare(this)
        if (intent == null) startShield() else consent.launch(intent)
    }
    private suspend fun stopShieldAndRestore():Boolean {
        ShieldState.log("Stop requested")
        val routing=SystemRouting(this)
        // Stop requests go to every NShield-owned service, not the selected UI mode.
        // Native service onDestroy cancels its session and restores its own journal.
        val nativeStopped=stopService(Intent(this,NativeRoutingService::class.java))
        val dnsStopped=stopService(Intent(this,DnsVpnService::class.java))
        val forwardStopped=stopService(Intent(this,ForwardVpnService::class.java))
        if(!nativeStopped&&!dnsStopped&&!forwardStopped&&!ShieldState.nativeActive.value&&!ShieldState.forwardActive.value){
            // Recover a stale startup status if Android has no corresponding service.
            ShieldState.status.value="Stopped"
        }
        val settled=kotlinx.coroutines.withTimeoutOrNull(12_000){
            while(!StopPolicy.canRestore(ShieldState.nativeActive.value,ShieldState.forwardActive.value,ShieldState.status.value))delay(100)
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
        val complete=StopPolicy.completed(ShieldState.status.value,ShieldState.nativeActive.value,ShieldState.forwardActive.value,routing.pending)
        if(complete){
            ShieldState.notice.value="NShield stopped. Original routing restored."
            ShieldState.log("Stop complete: no active NShield service or saved policy")
        }
        return complete
    }
    private fun startNative(manual:Boolean=false){
        if(ShieldState.status.value!="Stopped"||SystemRouting(this).pending)return
        if(!SystemRouting(this).permitted||!PrivilegeAudit.authorized()){
            ShieldState.notice.value="Authorize Shizuku and grant Write secure settings first";return
        }
        ShieldState.status.value="Starting native routing"
        try{startForegroundService(Intent(this,NativeRoutingService::class.java).setAction(if(manual)"manual" else "automatic"))}
        catch(e:Exception){ShieldState.status.value="Stopped";ShieldState.notice.value="Could not start system accelerator"}
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        forwardRequested=savedInstanceState?.getBoolean("forwardRequested",true)?:true
        LiveUpdater.init(this)
        setContent { N2K02Theme { Screen() } }
    }
    override fun onResume() { super.onResume(); LiveUpdater.onResume(this) }

    @OptIn(ExperimentalMaterial3Api::class,ExperimentalMaterial3ExpressiveApi::class)
    @Composable private fun Screen() {
        var page by rememberSaveable { mutableStateOf("Home") }
        val systemRouting=remember { SystemRouting(this@MainActivity) }
        var systemPending by remember { mutableStateOf(systemRouting.pending) }
        var privilege by remember { mutableStateOf(PrivilegeAudit.summary()) }
        var grant by remember { mutableStateOf(PrivilegeAudit.canWrite(this@MainActivity)) }
        var systemMessage by remember { mutableStateOf("") }
        var systemBusy by remember { mutableStateOf(false) }
        val systemScope=rememberCoroutineScope()
        DisposableEffect(Unit){
            val received=rikka.shizuku.Shizuku.OnBinderReceivedListener { privilege=PrivilegeAudit.summary() }
            val died=rikka.shizuku.Shizuku.OnBinderDeadListener { privilege=PrivilegeAudit.summary() }
            val permission=rikka.shizuku.Shizuku.OnRequestPermissionResultListener { _,_->privilege=PrivilegeAudit.summary() }
            rikka.shizuku.Shizuku.addBinderReceivedListenerSticky(received)
            rikka.shizuku.Shizuku.addBinderDeadListener(died)
            rikka.shizuku.Shizuku.addRequestPermissionResultListener(permission)
            onDispose{
                rikka.shizuku.Shizuku.removeBinderReceivedListener(received)
                rikka.shizuku.Shizuku.removeBinderDeadListener(died)
                rikka.shizuku.Shizuku.removeRequestPermissionResultListener(permission)
            }
        }
        val status by ShieldState.status.collectAsState()
        val blocked by ShieldState.blocked.collectAsState()
        val allowed by ShieldState.allowed.collectAsState()
        val failed by ShieldState.failed.collectAsState()
        val cached by ShieldState.cached.collectAsState()
        val dropped by ShieldState.dropped.collectAsState()
        val notice by ShieldState.notice.collectAsState()
        val forwardActive by ShieldState.forwardActive.collectAsState()
        val nativeActive by ShieldState.nativeActive.collectAsState()
        val nativeWifi by ShieldState.nativeWifi.collectAsState()
        val nativeMobile by ShieldState.nativeMobile.collectAsState()
        LaunchedEffect(status,nativeActive){systemPending=systemRouting.pending}
        val wifiReady by ShieldState.wifiReady.collectAsState()
        val mobileReady by ShieldState.mobileReady.collectAsState()
        val snackbar=remember { SnackbarHostState() }
        LaunchedEffect(notice){if(notice.isNotEmpty()){snackbar.showSnackbar(notice);if(ShieldState.notice.value==notice)ShieldState.notice.value=""}}
        val links by ShieldState.links.collectAsState()
        val forwardWifi by ShieldState.forwardWifiBytes.collectAsState()
        val forwardMobile by ShieldState.forwardMobileBytes.collectAsState()
        val forwardFlows by ShieldState.forwardFlows.collectAsState()
        val wifiQueries by ShieldState.wifiQueries.collectAsState()
        val mobileQueries by ShieldState.mobileQueries.collectAsState()
        val prefs = remember { getSharedPreferences("shield", MODE_PRIVATE) }
        var mode by remember { mutableStateOf(if(prefs.getString("mode","DNS")=="APP_BLOCK") ProtectionMode.APP_BLOCK else ProtectionMode.DNS) }
        var resolver by remember { mutableStateOf(Resolver.parse(prefs.getString("resolver",null))) }
        var selected by remember { mutableStateOf(AppSelection.sanitize(prefs.getStringSet("blockedApps",emptySet())?:emptySet(),packageName)) }
        var excluded by remember { mutableStateOf(AppSelection.sanitize(prefs.getStringSet("excludedApps",Exclusions.DEFAULT)?:Exclusions.DEFAULT,packageName)) }
        var nativeMode by remember { mutableStateOf(prefs.getBoolean("nativeMode",true)) }
        var cellular by remember { mutableStateOf(prefs.getBoolean("dnsCellularFailover",false)) }
        var appSearch by rememberSaveable { mutableStateOf("") }
        var mobileApps by remember { mutableStateOf(AppSelection.sanitize(prefs.getStringSet("mobileApps",emptySet())?:emptySet(),packageName)) }
        var networkSummary by remember { mutableStateOf("Checking networks") }
        var rules by remember { mutableStateOf(prefs.getString("rules", Rules.DEFAULT) ?: Rules.DEFAULT) }
        var rate by remember { mutableStateOf("Measuring…") }
        val active = status != "Stopped"||nativeActive||forwardActive
        val needsStop=StopPolicy.needsStop(status,nativeActive,forwardActive,systemPending)
        fun requestStop(quit:Boolean=false){
            if(systemBusy)return
            systemScope.launch{
                systemBusy=true
                try{
                    val stopped=stopShieldAndRestore()
                    systemPending=systemRouting.pending
                    if(quit&&stopped){LiveUpdater.controller.cancel();finishAndRemoveTask()}
                    else if(!stopped&&systemPending&&!ShieldState.nativeActive.value)page="System routing"
                }catch(e:Exception){ShieldState.notice.value="Stop failed: "+e.javaClass.simpleName}
                finally{systemBusy=false}
            }
        }
        var wifiSpeed by remember { mutableDoubleStateOf(0.0) }
        var mobileSpeed by remember { mutableDoubleStateOf(0.0) }
        LaunchedEffect(page,forwardActive) {
            wifiSpeed=0.0;mobileSpeed=0.0
            if(page=="Home"&&forwardActive) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){
                var w=ShieldState.forwardWifiBytes.value;var m=ShieldState.forwardMobileBytes.value;var t=SystemClock.elapsedRealtime()
                while(true){delay(1000);val nw=ShieldState.forwardWifiBytes.value;val nm=ShieldState.forwardMobileBytes.value;val nt=SystemClock.elapsedRealtime()
                    wifiSpeed=TrafficMetrics.mbps(nw,w,nt-t);mobileSpeed=TrafficMetrics.mbps(nm,m,nt-t);w=nw;m=nm;t=nt}
            }
        }
        LaunchedEffect(page,active) {
            if (page != "Home" || !NativeCore.available) return@LaunchedEffect
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var rx=TrafficStats.getTotalRxBytes(); var tx=TrafficStats.getTotalTxBytes(); var at=SystemClock.elapsedRealtime()
            while (true) {
                delay(2000)
                val nr=TrafficStats.getTotalRxBytes(); val nt=TrafficStats.getTotalTxBytes(); val now=SystemClock.elapsedRealtime()
                val cm=getSystemService(ConnectivityManager::class.java)
                val caps=cm.getNetworkCapabilities(cm.activeNetwork)
                val result=NativeCore.rate(nr,nt,now,rx,tx,at,caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true)
                networkSummary=cm.allNetworks.mapNotNull { n -> cm.getNetworkCapabilities(n)?.let { c ->
                    val name=when { c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)->"VPN";c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)->"Wi-Fi";c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)->"Mobile";c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)->"Ethernet";else->"Other" }
                    name+if(c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))" validated" else " unvalidated"
                }}.distinct().joinToString(" • ").ifEmpty{"Offline"}
                rate=if(result==null) "Unavailable" else "%.2f ↓ / %.2f ↑ Mbps".format(result[0]/1e6,result[1]/1e6)
                rx=nr;tx=nt;at=now
            }
        }
        }
        BackHandlerCompat(page != "Home") { page = if(page=="Settings") "Home" else "Settings" }
        Scaffold(
            snackbarHost={SnackbarHost(snackbar)},
            topBar = { TopAppBar(title = { Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
                Icon(when(page){"Home"->Icons.Rounded.Home;"Settings"->Icons.Rounded.Settings;"Updates"->Icons.Rounded.SystemUpdate;"Networks"->Icons.Rounded.Wifi;"System routing"->Icons.Rounded.Speed;"Excluded apps"->Icons.Rounded.Apps;"Blocked apps"->Icons.Rounded.Block;"Mobile apps"->Icons.Rounded.SignalCellularAlt;"Resolver","DNS rules"->Icons.Rounded.Dns;"Privileges"->Icons.Rounded.VpnKey;else->Icons.Rounded.Security},null)
                Spacer(Modifier.width(8.dp)); Text(page,modifier=Modifier.weight(1f),maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis); Spacer(Modifier.width(8.dp)); Icon(Icons.Rounded.Security,null); Spacer(Modifier.width(4.dp)); Text("NShield")
            } }) },
            bottomBar = { NavigationBar {
                NavigationBarItem(page=="Home",{page="Home"},{Icon(Icons.Rounded.Home,null)},label={Text("Home")})
                NavigationBarItem(page!="Home",{page="Settings"},{Icon(Icons.Rounded.Settings,null)},label={Text("Settings")})
                NavigationBarItem(false,{requestStop(true)},{Icon(Icons.Rounded.PowerSettingsNew,null)},label={Text("Quit")},enabled=!systemBusy)
            } }
        ) { pad ->
            if(page=="Updates") {
                val experimental by LiveUpdater.experimentalEnabled.collectAsState()
                N2K02UpdatePage(controller=LiveUpdater.controller, installGuard=LiveUpdater.installGuard, modifier=Modifier.padding(pad), experimentalEnabled=experimental, onExperimentalEnabledChange=LiveUpdater::setExperimentalEnabled)
            } else if(page in setOf("Excluded apps","Blocked apps","Mobile apps")){
                val excluding=page=="Excluded apps";val mobile=page=="Mobile apps"
                val saved=if(excluding)excluded else if(mobile)mobileApps else selected
                AppPicker(title=page,
                    description=if(excluding)"Bypass NShield. YouTube Music is excluded by default." else if(mobile)"Prefer mobile data in no-VPN mode. Exclusions take priority." else "Disconnect selected apps only in the optional firewall mode.",
                    query=appSearch,onQuery={appSearch=it},selected=saved,exclusions=excluded,isExclusion=excluding,
                    editable=!active&&!systemPending&&!systemBusy,
                    onToggle={pkg,checked->
                        val next=AppSelection.sanitize(if(checked)saved+pkg else saved-pkg,packageName)
                        if(excluding){excluded=next;prefs.edit().putStringSet("excludedApps",next).apply()}
                        else if(mobile){mobileApps=next;prefs.edit().putStringSet("mobileApps",next).apply()}
                        else{selected=next;prefs.edit().putStringSet("blockedApps",next).apply()}
                    },modifier=Modifier.padding(pad))
            } else Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=12.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                when(page) {
                    "Home" -> {
                        Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(30.dp),
                            colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.primaryContainer)){
                            Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                                    Icon(Icons.Rounded.Speed,null,modifier=Modifier.size(36.dp))
                                    Spacer(Modifier.weight(1f))
                                    StatusPill(if(privilege.firstOrNull()=="Shizuku shell UID 2000")"Shizuku connected" else "Shizuku optional",privilege.firstOrNull()=="Shizuku shell UID 2000")
                                }
                                Text(if(nativeActive||systemPending)"System accelerator" else "Internet accelerator",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)
                                Text(if(active)status else if(systemPending)"Restore previous system routing" else "Wi-Fi + mobile data",style=MaterialTheme.typography.bodyLarge)
                                val showNative=nativeActive||(!active&&nativeMode)
                                val nativeRate=(nativeWifi?.let{it.downMbps+it.upMbps}?:0.0)+(nativeMobile?.let{it.downMbps+it.upMbps}?:0.0)
                                Text(if(showNative&&nativeWifi==null&&nativeMobile==null)"— Mbps" else TrafficMetrics.speed(if(showNative)nativeRate else wifiSpeed+mobileSpeed),style=MaterialTheme.typography.displaySmall,fontWeight=FontWeight.Bold)
                                Text(if(showNative)"Device interface traffic • download + upload" else "Forwarded payload rate • download + upload",style=MaterialTheme.typography.labelMedium)
                                if(forwardActive&&status=="Waiting for internet links")LoadingIndicator()
                                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                    FilterChip(selected=nativeMode,onClick={nativeMode=true;prefs.edit().putBoolean("nativeMode",true).apply()},enabled=!active&&!systemPending,label={Text("System • no VPN")})
                                    FilterChip(selected=!nativeMode,onClick={nativeMode=false;prefs.edit().putBoolean("nativeMode",false).apply()},enabled=!active&&!systemPending,label={Text("Local VPN")})
                                }
                                Button(onClick={if(needsStop)requestStop() else if(nativeMode){if(grant&&privilege.firstOrNull()=="Shizuku shell UID 2000")startNative() else page="Privileges"}else requestShield(true)},enabled=!systemBusy&&(needsStop||NativeCore.available),
                                    modifier=Modifier.fillMaxWidth().heightIn(min=56.dp),shape=RoundedCornerShape(30.dp)){
                                    Icon(if(needsStop)Icons.Rounded.Stop else Icons.Rounded.PowerSettingsNew,null)
                                    Spacer(Modifier.width(8.dp));Text(if(systemBusy&&needsStop)"Stopping…" else if(needsStop)"Stop & restore" else if(nativeMode&&(!grant||privilege.firstOrNull()!="Shizuku shell UID 2000"))"Set up Shizuku" else "Start accelerator")
                                }
                                if(systemPending&&!nativeActive)TextButton(onClick={page="System routing"}){Text("Manage / restore system routing")}
                                Text(if(showNative)"No VPN • per-app routing • no NShield data cap" else "Local VPN • per-connection routing • no NShield data cap",style=MaterialTheme.typography.bodySmall)
                            }
                        }
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            LinkTile("Wi-Fi",Icons.Rounded.Wifi,wifiReady,wifiSpeed,forwardWifi,Modifier.weight(1f),nativeWifi,nativeActive||(!active&&nativeMode))
                            LinkTile("Mobile",Icons.Rounded.SignalCellularAlt,mobileReady,mobileSpeed,forwardMobile,Modifier.weight(1f),nativeMobile,nativeActive||(!active&&nativeMode))
                        }
                        SettingsGroup{
                            if(!nativeActive&&!nativeMode)ListItem(headlineContent={Text("Opened connections")},supportingContent={Text("TCP and UDP • current / last session")},leadingContent={Icon(Icons.Rounded.SwapHoriz,null)},trailingContent={Text(forwardFlows.toString(),style=MaterialTheme.typography.titleLarge)})
                            HorizontalDivider(Modifier.padding(horizontal=16.dp))
                            ListItem(headlineContent={Text("Device traffic estimate")},supportingContent={Text(networkSummary)},leadingContent={Icon(Icons.Rounded.BarChart,null)},trailingContent={Text(rate,style=MaterialTheme.typography.bodySmall)})
                            HorizontalDivider(Modifier.padding(horizontal=16.dp))
                            SettingsTile(Icons.Rounded.Apps,"Excluded apps","${excluded.size} saved • normal network routing",{appSearch="";page="Excluded apps"})
                        }
                        Text(if(nativeActive||nativeMode)"System mode distributes apps, not individual sockets. Interface counters include all device traffic." else "New connections can use either link. Existing connections may reconnect when a link is lost.",Modifier.padding(horizontal=8.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        if(android.os.Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
                            SettingsTile(Icons.Rounded.Notifications,"Enable notifications","Show accelerator status and Stop action",{notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)})
                        }
                    }
                    "Settings" -> {
                        SectionHeading("Acceleration")
                        SettingsGroup {
                            SettingsTile(Icons.Rounded.Wifi,"Wi-Fi & mobile data","Link status and network options",{page="Networks"})
                            SettingsTile(Icons.Rounded.Apps,"Excluded apps","${excluded.size} apps bypass NShield",{appSearch="";page="Excluded apps"})
                            SettingsTile(Icons.Rounded.Speed,"System routing","Alternative no-VPN app distribution",{page="System routing"})
                            SettingsTile(Icons.Rounded.SignalCellularAlt,"Mobile-preferred apps","Manual system routing selection",{appSearch="";page="Mobile apps"})
                        }
                        SectionHeading("Optional protection")
                        SettingsGroup{
                            SettingsTile(Icons.Rounded.Security,"Protection mode","DNS filtering or selected-app firewall",{page="Protection"})
                            SettingsTile(Icons.Rounded.Dns,"DNS resolver",resolver.title+" • optional encrypted DNS",{page="Resolver"})
                            SettingsTile(Icons.Rounded.FilterList,"DNS rules","Manage blocked domains",{page="DNS rules"})
                            SettingsTile(Icons.Rounded.Block,"Blocked apps","${selected.size} selected",{appSearch="";page="Blocked apps"})
                        }
                        HorizontalDivider(Modifier.padding(top=6.dp))
                        SectionHeading("System")
                        SettingsGroup{
                            SettingsTile(Icons.Rounded.VpnKey,"Shizuku & privileges",privilege.firstOrNull()?:"Unavailable",{page="Privileges"})
                            SettingsTile(Icons.Rounded.Info,"About & updates","App version and experimental releases",{page="Updates"})
                        }
                    }
                    "Protection" -> {
                        Text("Optional protection runs separately from acceleration. Android allows one VPN at a time.")
                        ProtectionMode.entries.forEach { item ->
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                RadioButton(selected=mode==item,enabled=!active,onClick={mode=item;prefs.edit().putString("mode",item.name).apply()})
                                Text(if(item==ProtectionMode.DNS)"DNS filtering" else "Block selected apps")
                            }
                        }
                        Button(onClick={if(needsStop)requestStop() else requestShield(false)},enabled=!systemBusy&&(needsStop||NativeCore.available),modifier=Modifier.fillMaxWidth()){
                            Text(if(needsStop)"Stop active mode" else "Start optional protection")
                        }
                        Text("DNS allowed: $allowed • blocked: $blocked • failed: $failed")
                        Text("Cache hits: $cached • denied packets: $dropped")
                    }
                    "Resolver" -> {
                        Text("DNS questions not blocked locally are sent to the selected provider over HTTPS. Stop protection to change.")
                        Resolver.entries.forEach { item ->
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                RadioButton(selected=resolver==item,enabled=!active,onClick={resolver=item;prefs.edit().putString("resolver",item.name).apply()})
                                Text(item.title)
                            }
                        }
                    }
                    "Networks" -> {
                        Text("Wi-Fi + cellular")
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Switch(checked=cellular,enabled=!active,onCheckedChange={cellular=it;prefs.edit().putBoolean("dnsCellularFailover",it).apply()})
                            Spacer(Modifier.width(8.dp));Text("Experimental DNS failover")
                        }
                        Text("Keeps cellular available while Wi-Fi is validated and retries failed encrypted DNS requests. Uses mobile data; stops on Data Saver, battery saver, severe thermal status or roaming. Daily attempt allowance: 64 attempts (64 KiB reserved each), not a measured carrier data cap.")
                        Text("The accelerator independently requests both networks without this DNS-only setting. Wi-Fi: "+if(wifiReady)"available" else "not acquired")
                        Text("Mobile: "+if(mobileReady)"available" else "not acquired")
                        Text("DNS failover requests: Wi-Fi "+wifiQueries+" / mobile "+mobileQueries)
                    }
                    "Privileges" -> {
                        Text("Shizuku authorization and actual shell permissions; grants do not imply system/root identity.")
                        privilege.forEach { Text(it) }
                        Button(onClick={runCatching{PrivilegeAudit.request()};privilege=PrivilegeAudit.summary()}){Text("Authorize Shizuku")}
                        Button(onClick={privilege=PrivilegeAudit.summary();grant=PrivilegeAudit.canWrite(this@MainActivity)}){Text("Refresh")}
                        Text("Write secure settings: "+if(grant)"granted to NShield" else "not granted")
                        Text("Only grant if you want the no-VPN routing experiment. This development permission persists until revoked.")
                        Button(enabled=!grant&&!systemBusy,onClick={systemScope.launch{
                            systemBusy=true
                            try{grant=PrivilegeAudit.grant(this@MainActivity);systemMessage=if(grant)"Permission verified" else "Grant unavailable"}
                            finally{systemBusy=false}
                        }}){Text("Grant Write secure settings")}
                        Text(systemMessage)
                    }
                    "System routing" -> {
                        Text("Maximum throughput • Wi-Fi + 4G/5G")
                        Text("No NShield bandwidth limit or mobile-data quota. No DNS filtering or firewall in this mode.")
                        Text("Automatic distribution uses all eligible launcher apps except exclusions. Selected apps prefer cellular; the remaining apps keep normal Wi-Fi routing. Not per-flow bonding. Android 13+ experiment; OEM support must be verified.")
                        Text("Uses paid mobile data. Stop restores original preferences. After force-stop, crash or reboot, use Restore if a journal remains. Existing OS preferences are preserved.")
                        Text("Mobile-preferred apps: "+(mobileApps-excluded).size)
                        Text(if(nativeActive)"Session active • Stop restores original routing" else if(systemPending)"Rollback saved: use Restore to remove NShield changes" else "No NShield system policy saved")
                        Button(enabled=(needsStop||(grant&&privilege.firstOrNull()=="Shizuku shell UID 2000"))&&!systemBusy,onClick={if(needsStop)requestStop()else startNative()}){Text(if(needsStop)"Stop & restore" else "Start automatic dual-network distribution")}
                        Text("Manual selection (optional)")
                        Button(enabled=!active&&!systemPending&&!systemBusy&&grant&&privilege.firstOrNull()=="Shizuku shell UID 2000",onClick={startNative(true)}){Text("Start manual app distribution")}
                        Button(enabled=systemPending&&!systemBusy,onClick={requestStop()}){Text("Restore original routing")}
                        Text(systemMessage)
                    }
                    "DNS rules" -> {
                        Text("One domain per line. Matching subdomains are blocked. Stop filtering before changing rules.")
                        OutlinedTextField(rules,{if(it.length<=262144)rules=it},modifier=Modifier.fillMaxWidth(),enabled=!active,label={Text("Blocked domains")})
                        Button(enabled=!active,onClick={rules=Rules.normalize(rules);prefs.edit().putString("rules",rules).apply();ShieldState.log("DNS rules saved")}){Text("Save")}
                    }
                }
            }
        }
    }
}
@Composable private fun BackHandlerCompat(enabled:Boolean,onBack:()->Unit) { androidx.activity.compose.BackHandler(enabled=enabled,onBack=onBack) }
