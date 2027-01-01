package dev.n2k02.nshield

import android.app.Activity
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import android.content.Intent
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException

@Composable
internal fun BondingLabPage(editable:Boolean,onStop:()->Unit){
    val context=LocalContext.current
    val active by ShieldState.bondingLabActive.collectAsState()
    val status by ShieldState.status.collectAsState()
    val traffic by ShieldState.bondingLabTraffic.collectAsState()
    var saved by remember{mutableStateOf(BondingPreferences.load(context))}
    val scope=rememberCoroutineScope()
    var importing by remember{mutableStateOf(false)}
    var requested by remember{mutableStateOf<BondingConfig?>(null)}
    var requestInternet by remember{mutableStateOf(false)}
    var approved by remember{mutableStateOf(BondingPreferences.internetApproved(context))}
    var explainInternet by remember{mutableStateOf(false)}
    fun launch(config:BondingConfig,internet:Boolean){
        if(internet&&!BondingPreferences.approveInternet(context,true))return
        if(BondingLaunch.start(context,config,internet)){approved=BondingPreferences.internetApproved(context)}
        else ShieldState.notice.value="Unable to start bonding. Check VPN and relay setup."
    }
    val consent=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
        val config=requested;requested=null
        if(result.resultCode==Activity.RESULT_OK&&config!=null)launch(config,requestInternet)
    }
    fun beginVpn(config:BondingConfig,internet:Boolean){
        if(BondingLaunch.existingVpn(context)){ShieldState.notice.value="Stop the existing VPN first.";return}
        requestInternet=internet
        val intent=VpnService.prepare(context)
        if(intent==null)launch(config,internet)else{requested=config;consent.launch(intent)}
    }
    var pendingLocal by remember{mutableStateOf<BondingConfig?>(null)}
    val localConsent=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){granted->
        val config=pendingLocal;pendingLocal=null
        if(!granted)ShieldState.notice.value="Local discovery requires local network permission."
        if(config!=null)beginVpn(config,requestInternet)
    }
    fun begin(config:BondingConfig,internet:Boolean){
        requestInternet=internet
        if(!RelayDiscovery.permitted(context)){pendingLocal=config;localConsent.launch(RelayDiscovery.PERMISSION)}
        else beginVpn(config,internet)
    }
    if(explainInternet){
        AlertDialog(onDismissRequest={explainInternet=false},title={Text("Enable internet bonding?")},
            text={Text("Eligible IPv4 and IPv6 TCP/UDP traffic will go through your trusted relay when Multipath QUIC is available. The authenticated TLS fallback is IPv4 only. Private destinations are blocked. The relay can observe destination addresses and unencrypted traffic. Home Start will select bonding automatically. Both links must reach the relay.")},
            confirmButton={TextButton(onClick={explainInternet=false;saved?.let{begin(it,true)}}){Text("Enable and start")}},
            dismissButton={TextButton(onClick={explainInternet=false}){Text("Cancel")}})
    }
    val canEdit=editable&&requested==null&&pendingLocal==null&&!importing
    val scan=rememberLauncherForActivityResult(ScanContract()){result->
        val value=result.contents
        if(value!=null&&editable&&!importing&&ShieldState.status.value=="Stopped"){
            importing=true
            scope.launch{
                try{
                    saved=withContext(Dispatchers.IO){
                        val raw=PairingQr.decode(value)
                        try{raw.inputStream().use{BondingPreferences.importProfile(context,it)}}finally{raw.fill(0)}
                    }
                    approved=false
                    ShieldState.notice.value="Relay paired."
                    explainInternet=true
                }catch(e:CancellationException){throw e}
                catch(_:Exception){ShieldState.notice.value="Invalid nShield pairing QR."}
                finally{importing=false}
            }
        }
    }
    val importProfile=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null&&editable&&!importing){
            importing=true
            scope.launch{
                try{
                    saved=withContext(Dispatchers.IO){
                        context.contentResolver.openInputStream(uri)?.use{BondingPreferences.importProfile(context,it)}?:error("File unavailable")
                    }
                    approved=false
                    ShieldState.notice.value="Relay paired. Delete the original secret pairing file."
                    explainInternet=true
                }catch(e:CancellationException){throw e}
                catch(_:Exception){ShieldState.notice.value="Invalid or unavailable nShield pairing file."}
                finally{importing=false}
            }
        }
    }
    Card(shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)){
        Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text("Private bonding lab",style=MaterialTheme.typography.titleLarge)
            Text("Free self-hosted Rust relay. Encryption credentials and connection settings are generated by the relay; import its pairing file once. No purchased certificate, domain or subscription.")
            Text(if(saved==null)"No relay paired • Normal accelerator is available" else "Relay paired • Automatic configuration",style=MaterialTheme.typography.titleMedium)
            if(!active){
                Button(enabled=canEdit,onClick={scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("Scan your nShield relay QR").setBeepEnabled(false).setBarcodeImageEnabled(false).setOrientationLocked(false))},modifier=Modifier.fillMaxWidth()){Text("Scan pairing QR")}
                FilledTonalButton(enabled=canEdit,onClick={importProfile.launch(arrayOf("application/json","application/octet-stream","text/plain"))},modifier=Modifier.fillMaxWidth()){
                    Text(if(importing)"Pairing…" else if(saved==null)"Import pairing file" else "Replace relay pairing")
                }
                if(saved!=null)TextButton(enabled=canEdit,onClick={if(BondingPreferences.clear(context)){saved=null;approved=false}}){Text("Forget relay")}
            }
            if(active){
                Text(status,style=MaterialTheme.typography.titleMedium)
                Text("Wi-Fi  ↑ "+TrafficMetrics.bytes(traffic.wifiUp)+"   ↓ "+TrafficMetrics.bytes(traffic.wifiDown))
                Text("Mobile  ↑ "+TrafficMetrics.bytes(traffic.mobileUp)+"   ↓ "+TrafficMetrics.bytes(traffic.mobileDown))
                Text(if(status.startsWith("Multipath QUIC"))"QUIC path UDP bytes, including protocol overhead and retransmissions; not application goodput." else "TLS stream bytes, including framing; not physical-link rates or unique application goodput.",style=MaterialTheme.typography.bodySmall)
                Button(onClick=onStop,modifier=Modifier.fillMaxWidth()){Text("Stop bonding lab")}
            }else if(saved!=null){
                Button(enabled=canEdit&&android.os.Build.VERSION.SDK_INT>=29,onClick={
                    if(approved)saved?.let{begin(it,true)}else explainInternet=true
                },modifier=Modifier.fillMaxWidth()){Text("Start internet bonding")}
                FilledTonalButton(enabled=canEdit,onClick={saved?.let{begin(it,false)}},modifier=Modifier.fillMaxWidth()){Text("Test relay only")}
                if(approved)TextButton(enabled=canEdit,onClick={if(BondingPreferences.approveInternet(context,false))approved=false}){Text("Use system accelerator on Home")}
            }
            Text("Internet mode supports experimental IPv4/IPv6 TCP/UDP with Multipath QUIC; legacy TLS is IPv4 only. A reachable relay is required. With no approved relay, Home Start uses the system accelerator.",style=MaterialTheme.typography.bodySmall)
        }
    }
}
