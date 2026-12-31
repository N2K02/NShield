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
    private var forwardRequested=false
    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) startShield()
    }
    private fun startShield() {
        val prefs=getSharedPreferences("shield",MODE_PRIVATE)
        if(!forwardRequested && prefs.getString("mode","DNS")=="APP_BLOCK" && Exclusions.blocked(prefs.getStringSet("blockedApps",emptySet())?:emptySet(),prefs.getStringSet("excludedApps",Exclusions.DEFAULT)?:Exclusions.DEFAULT,packageName).isEmpty()){
            ShieldState.log("Select apps in Settings before starting app blocking");return
        }
        ShieldState.status.value="Starting"
        try { startForegroundService(Intent(this,if(forwardRequested)ForwardVpnService::class.java else DnsVpnService::class.java).setAction("start")) }
        catch(e:Exception){ShieldState.status.value="Stopped";ShieldState.log("Start failed: "+e.javaClass.simpleName)}
    }
    private fun requestShield(forward:Boolean=false) {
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
    private fun stopShield() { stopService(Intent(this, DnsVpnService::class.java));stopService(Intent(this,ForwardVpnService::class.java)) }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LiveUpdater.init(this)
        setContent { N2K02Theme { Screen() } }
    }
    override fun onResume() { super.onResume(); LiveUpdater.onResume(this) }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable private fun Screen() {
        var page by remember { mutableStateOf("Home") }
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
        val logs by ShieldState.logs.collectAsState()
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
        var cellular by remember { mutableStateOf(prefs.getBoolean("dnsCellularFailover",false)) }
        var appSearch by remember { mutableStateOf("") }
        var mobileApps by remember { mutableStateOf(AppSelection.sanitize(prefs.getStringSet("mobileApps",emptySet())?:emptySet(),packageName)) }
        var networkSummary by remember { mutableStateOf("Checking networks") }
        var rules by remember { mutableStateOf(prefs.getString("rules", Rules.DEFAULT) ?: Rules.DEFAULT) }
        var rate by remember { mutableStateOf("Measuring…") }
        val active = status != "Stopped"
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
            topBar = { TopAppBar(title = { Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
                Icon(when(page){"Home"->Icons.Default.Home;"Settings"->Icons.Default.Settings;"Updates"->Icons.Default.Refresh;"Logs"->Icons.Default.List;else->Icons.Default.Security},null)
                Spacer(Modifier.width(8.dp)); Text(page); Spacer(Modifier.weight(1f)); Icon(Icons.Default.Security,null); Spacer(Modifier.width(4.dp)); Text("NShield")
            } }) },
            bottomBar = { NavigationBar {
                NavigationBarItem(page=="Home",{page="Home"},{Icon(Icons.Default.Home,null)},label={Text("Home")})
                NavigationBarItem(page!="Home",{page="Settings"},{Icon(Icons.Default.Settings,null)},label={Text("Settings")})
                NavigationBarItem(false,{ if(!systemBusy)systemScope.launch { stopShield(); if(systemRouting.pending){systemMessage=withContext(Dispatchers.IO){systemRouting.restore()};systemPending=systemRouting.pending}; if(!systemPending){LiveUpdater.controller.cancel();finishAndRemoveTask()}else page="System routing" } },{Icon(Icons.Default.ExitToApp,null)},label={Text("Quit")})
            } }
        ) { pad ->
            if(page=="Updates") {
                val experimental by LiveUpdater.experimentalEnabled.collectAsState()
                N2K02UpdatePage(controller=LiveUpdater.controller, installGuard=LiveUpdater.installGuard, modifier=Modifier.padding(pad), experimentalEnabled=experimental, onExperimentalEnabledChange=LiveUpdater::setExperimentalEnabled)
            } else Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                when(page) {
                    "Home" -> {
                        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                            Text(if(systemPending)"System routing configured" else "Internet accelerator",style=MaterialTheme.typography.titleLarge)
                            Text("Wi-Fi + 4G/5G • no NShield speed or data cap")
                            Button(onClick={if(active)stopShield() else requestShield(true)},enabled=!systemPending&&!systemBusy&&NativeCore.available){Text(if(active)"Stop active mode" else "Start dual-link accelerator (experimental)")}
                            Text("Local VPN • Cloudflare DNS • no external tunnel server. Uses mobile data. Existing sessions may reconnect.")
                            TextButton(onClick={page="System routing"},enabled=!active&&!systemBusy){Text("Alternative: no-VPN app distribution")}
                            Text("Optional DNS and firewall • "+status)
                            Text((if(mode==ProtectionMode.DNS)"DNS filtering" else "Selected-app firewall")+" • Rust engine "+if(NativeCore.available)"loaded" else "unavailable")
                            Text(privilege.firstOrNull()?:"Shizuku unavailable")
                            if(systemPending) Text("System preference saved • verify actual traffic on both links; restore in Settings")
                            Button(onClick={if(active)stopShield() else requestShield()},enabled=NativeCore.available&&!systemPending&&!systemBusy){Text(if(active)"Stop" else "Start protection")}
                            Text(if(mode==ProtectionMode.DNS) "Resolver: "+resolver.title+". Private DNS and app-owned resolvers may bypass filtering." else "Selected apps: "+selected.size+". Blocks all routed traffic for those apps while active; other apps are unaffected.")
                        } }
                        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp)) {
                            Text("Device traffic estimate",style=MaterialTheme.typography.titleMedium);Text(rate)
                            Text(networkSummary)
                            Text(links)
                            Text("Forwarded payload: Wi-Fi "+forwardWifi+" B / Mobile "+forwardMobile+" B")
                            Text("Opened TCP/UDP flows: "+forwardFlows)
                            Text("DNS requests: Wi-Fi "+wifiQueries+" / Mobile "+mobileQueries)
                            Text("Excluded apps: "+excluded.size)
                            Text("Allowed: "+allowed+"   DNS blocked: "+blocked+"   Failed: "+failed)
                            Text("Cache hits: "+cached+"   Packets denied: "+dropped)
                        } }
                        Text("Dual-link forwarding distributes separate connections. It does not bond one TCP/UDP flow or migrate established connections. DNS and firewall are separate optional modes.")
                    }
                    "Settings" -> {
                        TextButton(onClick={page="Protection"}){Text("Protection mode")}
                        TextButton(onClick={page="DNS rules"}){Text("DNS rules")}
                        TextButton(onClick={appSearch="";page="Excluded apps"}){Text("Excluded apps")}
                        TextButton(onClick={appSearch="";page="Blocked apps"}){Text("Blocked apps")}
                        TextButton(onClick={page="Networks"}){Text("Wi-Fi & mobile data")}
                        TextButton(onClick={page="System routing"}){Text("Internet accelerator (no VPN)")}
                        TextButton(onClick={appSearch="";page="Mobile apps"}){Text("Mobile-preferred apps")}
                        TextButton(onClick={page="Privileges"}){Text("Shizuku & privileges")}
                        TextButton(onClick={page="Resolver"}){Text("Encrypted DNS resolver")}
                        HorizontalDivider()
                        TextButton(onClick={page="Logs"}){Text("Logs")}
                        TextButton(onClick={page="Updates"}){Text("About & updates")}
                    }
                    "Protection" -> {
                        Text("Stop protection before changing modes. Android allows one VPN at a time.")
                        ProtectionMode.entries.forEach { item ->
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                RadioButton(selected=mode==item,enabled=!active,onClick={mode=item;prefs.edit().putString("mode",item.name).apply()})
                                Text(if(item==ProtectionMode.DNS)"DNS filtering" else "Block selected apps")
                            }
                        }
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
                        Text("Full application traffic acceleration is not yet available. No secondary radio is requested unless this switch is enabled.")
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
                        Text("May use paid mobile data. Preferences persist across crashes, force-stop and reboot until restored. Excluded apps are never added by NShield. Existing OS preferences are preserved.")
                        Text("Mobile-preferred apps: "+(mobileApps-excluded).size)
                        Text(if(systemPending)"Rollback saved: use Restore to remove NShield changes" else "No NShield system policy saved")
                        Button(enabled=!active&&!systemPending&&!systemBusy&&grant&&PrivilegeAudit.authorized(),onClick={systemScope.launch{
                            systemBusy=true
                            try{systemMessage=withContext(Dispatchers.IO){systemRouting.applyAutomatic(excluded)};systemPending=systemRouting.pending}
                            finally{systemBusy=false}
                        }}){Text("Start automatic dual-network distribution")}
                        Text("Manual selection (optional)")
                        Button(enabled=!active&&!systemPending&&!systemBusy&&grant&&PrivilegeAudit.authorized(),onClick={systemScope.launch{
                            systemBusy=true
                            try{systemMessage=withContext(Dispatchers.IO){systemRouting.apply(mobileApps,excluded)};systemPending=systemRouting.pending}
                            finally{systemBusy=false}
                        }}){Text("Apply selected mobile preference")}
                        Button(enabled=systemPending&&!systemBusy,onClick={systemScope.launch{
                            systemBusy=true
                            try{systemMessage=withContext(Dispatchers.IO){systemRouting.restore()};systemPending=systemRouting.pending}
                            finally{systemBusy=false}
                        }}){Text("Restore original routing")}
                        Text(systemMessage)
                    }
                    "Excluded apps", "Blocked apps", "Mobile apps" -> {
                        val excluding=page=="Excluded apps"
                        val mobile=page=="Mobile apps"
                        Text(if(excluding)"Excluded apps bypass NShield completely, including DNS filtering and app blocking. YouTube Music is excluded by default; you can change this. Stop protection before editing." else if(mobile)"Select apps that should prefer cellular in system routing mode. Exclusions take precedence. Restore system routing before editing." else "Select apps to disconnect completely in app-block mode. Exclusions take precedence. Stop protection before editing.")
                        OutlinedTextField(appSearch,{appSearch=it},modifier=Modifier.fillMaxWidth(),singleLine=true,label={Text("Search apps or package")})
                        val apps=remember {
                            packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)
                                .filter{it.activityInfo.packageName!=packageName}.distinctBy{it.activityInfo.packageName}
                                .map{it.activityInfo.packageName to it.loadLabel(packageManager).toString()}.sortedBy{it.second.lowercase()}
                        }
                        val saved=if(excluding)excluded else if(mobile)mobileApps else selected
                        val shown=(apps + saved.filter { p->apps.none{it.first==p} }.map{it to it}).filter{it.first.contains(appSearch,true)||it.second.contains(appSearch,true)}
                        shown.forEach { (pkg,label) ->
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Checkbox(checked=pkg in saved,enabled=!active&&!systemPending&&!systemBusy&&(excluding||pkg !in excluded),onCheckedChange={checked->
                                    val next=AppSelection.sanitize(if(checked)saved+pkg else saved-pkg,packageName)
                                    if(excluding){excluded=next;prefs.edit().putStringSet("excludedApps",next).apply()}
                                    else if(mobile){mobileApps=next;prefs.edit().putStringSet("mobileApps",next).apply()}
                                    else{selected=next;prefs.edit().putStringSet("blockedApps",next).apply()}
                                })
                                Column { Text(label);Text(pkg+(if(!excluding&&pkg in excluded)" • excluded" else ""),style=MaterialTheme.typography.bodySmall) }
                            }
                        }
                    }
                    "DNS rules" -> {
                        Text("One domain per line. Matching subdomains are blocked. Stop filtering before changing rules.")
                        OutlinedTextField(rules,{if(it.length<=262144)rules=it},modifier=Modifier.fillMaxWidth(),enabled=!active,label={Text("Blocked domains")})
                        Button(enabled=!active,onClick={rules=Rules.normalize(rules);prefs.edit().putString("rules",rules).apply();ShieldState.log("DNS rules saved")}){Text("Save")}
                    }
                    "Logs" -> { Text("Local diagnostic events only; no domain names or payloads."); logs.forEach { Text(it) }; TextButton(onClick={ShieldState.logs.value=emptyList()}){Text("Clear")} }
                }
            }
        }
    }
}
@Composable private fun BackHandlerCompat(enabled:Boolean,onBack:()->Unit) { androidx.activity.compose.BackHandler(enabled=enabled,onBack=onBack) }
