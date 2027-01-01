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
    var saved by remember{mutableStateOf(BondingPreferences.load(context))}
    var host by rememberSaveable{mutableStateOf(saved?.host.orEmpty())}
    var alias by rememberSaveable{mutableStateOf(saved?.alias.orEmpty())}
    var editing by rememberSaveable{mutableStateOf(saved==null)}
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
                .putExtra("host",config.host).putExtra("alias",config.alias))
        }catch(_:Exception){
            ShieldState.bondingLabActive.value=false;ShieldState.status.value="Stopped"
            ShieldState.notice.value="Could not start bonding lab."
        }
    }
    val consent=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
        val config=requested;requested=null
        if(result.resultCode==Activity.RESULT_OK&&config!=null)launch(config)
    }
    val config=BondingConfig.parse(host,alias)
    val canEdit=editable&&requested==null
    Card(shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)){
        Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text("Private bonding lab",style=MaterialTheme.typography.titleLarge)
            Text("Automatically discovers the relay address on Wi-Fi and mobile data, chooses transport ports and calculates link weights. One-time setup is needed for your trusted relay.")
            if(editing){
                OutlinedTextField(host,{host=it},Modifier.fillMaxWidth(),enabled=canEdit,singleLine=true,label={Text("Relay hostname")})
                FilledTonalButton(enabled=canEdit&&activity!=null,onClick={
                    activity?.let{a->KeyChain.choosePrivateKeyAlias(a,{selected->a.runOnUiThread{if(selected!=null)alias=selected}},null,null,null,-1,alias.takeIf{it.isNotEmpty()})}
                },modifier=Modifier.fillMaxWidth()){Text(if(alias.isBlank())"Choose client certificate" else "Client certificate selected")}
                Button(enabled=canEdit&&config!=null,onClick={
                    config?.let{c->
                        if(BondingPreferences.save(context,c)){saved=c;editing=false}
                        else ShieldState.notice.value="Could not save relay setup."
                    }
                },modifier=Modifier.fillMaxWidth()){Text("Save setup")}
            }else{
                Text(saved?.host.orEmpty(),style=MaterialTheme.typography.titleMedium)
                Text("Relay configured • Automatic network settings",style=MaterialTheme.typography.bodySmall)
                if(!active)TextButton(enabled=canEdit,onClick={editing=true}){Text("Change relay")}
            }
            if(active){
                Text(status,style=MaterialTheme.typography.titleMedium)
                Text("Wi-Fi  ↑ "+TrafficMetrics.bytes(traffic.wifiUp)+"   ↓ "+TrafficMetrics.bytes(traffic.wifiDown))
                Text("Mobile  ↑ "+TrafficMetrics.bytes(traffic.mobileUp)+"   ↓ "+TrafficMetrics.bytes(traffic.mobileDown))
                Text("TLS stream bytes, including framing; not physical-link rates or unique application goodput.",style=MaterialTheme.typography.bodySmall)
                Button(onClick=onStop,modifier=Modifier.fillMaxWidth()){Text("Stop bonding lab")}
            }else if(!editing){
                Button(enabled=canEdit&&saved!=null,onClick={
                    if(existingVpn()){ShieldState.notice.value="Stop the existing VPN before starting the bonding lab."}
                    else saved?.let{c->
                        val intent=VpnService.prepare(context)
                        if(intent==null)launch(c) else{requested=c;consent.launch(intent)}
                    }
                },modifier=Modifier.fillMaxWidth()){Text("Start private test tunnel")}
            }
            Text("Private test route only. The normal Home accelerator remains automatic and does not require a relay. No internet-wide VPN is enabled.",style=MaterialTheme.typography.bodySmall)
        }
    }
}
