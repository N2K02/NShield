package dev.n2k02.nshield

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.security.KeyChain
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
internal fun BondingLabPage(editable:Boolean,onStop:()->Unit){
    val context=LocalContext.current
    val activity=context as? Activity
    val active by ShieldState.bondingLabActive.collectAsState()
    val status by ShieldState.status.collectAsState()
    val traffic by ShieldState.bondingLabTraffic.collectAsState()
    var host by rememberSaveable{mutableStateOf("")}
    var ip by rememberSaveable{mutableStateOf("")}
    var wifiPort by rememberSaveable{mutableStateOf("8443")}
    var mobilePort by rememberSaveable{mutableStateOf("8444")}
    var alias by rememberSaveable{mutableStateOf("")}
    var requested by remember{mutableStateOf<BondingConfig?>(null)}
    fun existingVpn():Boolean{
        val cm=context.getSystemService(android.net.ConnectivityManager::class.java)
        return cm.allNetworks.any{cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)==true}
    }
    fun launch(config:BondingConfig){
        if(ShieldState.status.value!="Stopped"||SystemRouting(context).pending||existingVpn())return
        ShieldState.bondingLabActive.value=true
        ShieldState.status.value="Starting bonding lab"
        try{
            context.startForegroundService(Intent(context,BondingLabService::class.java).setAction("start")
                .putExtra("host",config.host).putExtra("ip",config.ip)
                .putExtra("wifiPort",config.wifiPort.toString()).putExtra("mobilePort",config.mobilePort.toString()).putExtra("alias",config.alias))
        }catch(_:Exception){
            ShieldState.bondingLabActive.value=false;ShieldState.status.value="Stopped"
            ShieldState.notice.value="Could not start bonding lab."
        }
    }
    val consent=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
        val config=requested;requested=null
        if(result.resultCode==Activity.RESULT_OK&&config!=null)launch(config)
    }
    val config=BondingConfig.parse(host,ip,wifiPort,mobilePort,alias)
    val canEdit=editable&&requested==null
    Card(shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)){
        Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text("Private bonding lab",style=MaterialTheme.typography.titleLarge)
            Text("Experimental Rust packet forwarding over two mutually authenticated TLS lanes. Only 10.77.0.1 is routed through the VPN; normal internet traffic is unchanged. Requires your own configured relay and an Android client certificate.")
            OutlinedTextField(host,{host=it},Modifier.fillMaxWidth(),enabled=canEdit,singleLine=true,label={Text("Relay TLS hostname")})
            OutlinedTextField(ip,{ip=it},Modifier.fillMaxWidth(),enabled=canEdit,singleLine=true,label={Text("Relay IPv4 address")})
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedTextField(wifiPort,{wifiPort=it},Modifier.weight(1f),enabled=canEdit,singleLine=true,label={Text("Wi-Fi port")})
                OutlinedTextField(mobilePort,{mobilePort=it},Modifier.weight(1f),enabled=canEdit,singleLine=true,label={Text("Mobile port")})
            }
            FilledTonalButton(enabled=canEdit&&activity!=null,onClick={
                activity?.let{a->KeyChain.choosePrivateKeyAlias(a,{selected->a.runOnUiThread{alias=selected.orEmpty()}},null,null,null,-1,alias.takeIf{it.isNotEmpty()})}
            },modifier=Modifier.fillMaxWidth()){Text(if(alias.isBlank())"Choose client certificate" else "Client certificate selected")}
            if(active){
                Text(status,style=MaterialTheme.typography.titleMedium)
                Text("Wi-Fi  ↑ "+TrafficMetrics.bytes(traffic.wifiUp)+"   ↓ "+TrafficMetrics.bytes(traffic.wifiDown))
                Text("Mobile  ↑ "+TrafficMetrics.bytes(traffic.mobileUp)+"   ↓ "+TrafficMetrics.bytes(traffic.mobileDown))
                Text("TLS stream bytes, including framing; not physical-link rates or unique application goodput.",style=MaterialTheme.typography.bodySmall)
                Button(onClick=onStop,modifier=Modifier.fillMaxWidth()){Text("Stop bonding lab")}
            }else{
                Button(enabled=canEdit&&config!=null,onClick={
                    if(existingVpn()){ShieldState.notice.value="Stop the existing VPN before starting the bonding lab."}
                    else config?.let{c->
                        val intent=VpnService.prepare(context)
                        if(intent==null)launch(c) else{requested=c;consent.launch(intent)}
                    }
                },modifier=Modifier.fillMaxWidth()){Text("Start private test tunnel")}
            }
            Text("No default route, no automatic activation, no speed guarantee. Test the private relay address with an eligible external app.",style=MaterialTheme.typography.bodySmall)
        }
    }
}
