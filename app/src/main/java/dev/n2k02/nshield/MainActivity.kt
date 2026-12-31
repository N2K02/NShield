package dev.n2k02.nshield

import android.content.Intent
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

class MainActivity : ComponentActivity() {
    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) startShield()
    }
    private fun startShield() { startForegroundService(Intent(this, DnsVpnService::class.java).setAction("start")) }
    private fun requestShield() {
        if (!NativeCore.available) { ShieldState.log("Native engine unavailable"); return }
        val cm = getSystemService(ConnectivityManager::class.java)
        if (cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
            ShieldState.log("Another VPN is active; stop it before starting NShield")
            return
        }
        val intent = VpnService.prepare(this)
        if (intent == null) startShield() else consent.launch(intent)
    }
    private fun stopShield() { stopService(Intent(this, DnsVpnService::class.java)) }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LiveUpdater.init(this)
        setContent { N2K02Theme { Screen() } }
    }
    override fun onResume() { super.onResume(); LiveUpdater.onResume(this) }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable private fun Screen() {
        var page by remember { mutableStateOf("Home") }
        val status by ShieldState.status.collectAsState()
        val blocked by ShieldState.blocked.collectAsState()
        val allowed by ShieldState.allowed.collectAsState()
        val failed by ShieldState.failed.collectAsState()
        val logs by ShieldState.logs.collectAsState()
        val prefs = remember { getSharedPreferences("shield", MODE_PRIVATE) }
        var rules by remember { mutableStateOf(prefs.getString("rules", Rules.DEFAULT) ?: Rules.DEFAULT) }
        var rate by remember { mutableStateOf("Measuring…") }
        val active = status != "Stopped"
        LaunchedEffect(page) {
            if (page != "Home" || !NativeCore.available) return@LaunchedEffect
            var rx=TrafficStats.getTotalRxBytes(); var tx=TrafficStats.getTotalTxBytes(); var at=SystemClock.elapsedRealtime()
            while (true) {
                delay(2000)
                val nr=TrafficStats.getTotalRxBytes(); val nt=TrafficStats.getTotalTxBytes(); val now=SystemClock.elapsedRealtime()
                val result=NativeCore.rate(nr,nt,now,rx,tx,at,active)
                rate=if(result==null) "Unavailable" else "%.2f ↓ / %.2f ↑ Mbps".format(result[0]/1e6,result[1]/1e6)
                rx=nr;tx=nt;at=now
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
                NavigationBarItem(false,{ stopShield(); LiveUpdater.controller.cancel(); finishAndRemoveTask() },{Icon(Icons.Default.ExitToApp,null)},label={Text("Quit")})
            } }
        ) { pad ->
            if(page=="Updates") {
                val experimental by LiveUpdater.experimentalEnabled.collectAsState()
                N2K02UpdatePage(controller=LiveUpdater.controller, installGuard=LiveUpdater.installGuard, modifier=Modifier.padding(pad), experimentalEnabled=experimental, onExperimentalEnabledChange=LiveUpdater::setExperimentalEnabled)
            } else Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                when(page) {
                    "Home" -> {
                        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                            Text(status,style=MaterialTheme.typography.titleLarge)
                            Text("DNS-only protection • Rust engine " + if(NativeCore.available) "loaded" else "unavailable")
                            Text("ADB integration not enabled")
                            Button(onClick={if(active)stopShield() else requestShield()},enabled=NativeCore.available){Text(if(active)"Stop" else "Start DNS filtering")}
                            Text("Uses Google DNS over HTTPS. Apps with their own DNS or Private DNS may bypass filtering. Not a full traffic firewall.")
                        } }
                        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp)) {
                            Text("Device traffic estimate",style=MaterialTheme.typography.titleMedium);Text(rate)
                            Text("Allowed: " + allowed + "   Blocked: " + blocked + "   Failed: " + failed)
                        } }
                        Text("Full tunnel, app firewall and network bonding are not enabled in this build.")
                    }
                    "Settings" -> {
                        TextButton(onClick={page="DNS rules"}){Text("DNS rules")}
                        HorizontalDivider()
                        TextButton(onClick={page="Logs"}){Text("Logs")}
                        TextButton(onClick={page="Updates"}){Text("About & updates")}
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
