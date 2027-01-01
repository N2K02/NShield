package dev.n2k02.nshield

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.mqvpn.sdk.core.MqvpnManager
import com.mqvpn.sdk.core.MqvpnSdk
import com.mqvpn.sdk.core.model.LinkParse
import com.mqvpn.sdk.core.model.MqvpnConfig
import com.mqvpn.sdk.core.model.MqvpnState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/** Opt-in lab only. Credentials are process-local, never saved to preferences,
 * logs, intents or Compose saved state. The relay is supplied by the user. */
internal object BondingFeature{
    const val available=true
    internal data class Request(val config:MqvpnConfig,val allowed:Map<Int,String>)
    private val active=MutableStateFlow(false)
    val running=active.asStateFlow()
    internal val failure=MutableStateFlow("")
    private var pending:Request?=null // main thread only
    internal fun takeRequest():Request?=pending.also{pending=null}
    internal fun markStopped(){pending=null;active.value=false}
    internal fun canStart(context:Context):Boolean=runCatching{
        val cm=context.getSystemService(ConnectivityManager::class.java)
        val vpn=cm.activeNetwork?.let{cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)}==true
        BondingGate.mayStart(ShieldState.nativeActive.value,ShieldState.status.value,SystemRouting(context).pending,vpn)
    }.getOrDefault(false)

    private fun parse(raw:String):MqvpnConfig?{
        val value=raw.trim()
        if(!BondingGate.validLinkSize(value.length)||!value.startsWith("mqvpn://"))return null
        return try{
            val link=(MqvpnSdk.parseLink(value) as? LinkParse.Ok)?.link?:return null
            if(!BondingGate.validPort(link.port)||link.authKey.isBlank())return null
            MqvpnConfig(serverAddress=link.host,serverPort=link.port,authKey=link.authKey,
                insecure=false,serverPin=link.pin.takeIf{it.isNotEmpty()},multipathEnabled=true,
                scheduler=MqvpnConfig.Scheduler.WLB_UDP_PIN,requestServerScheduler=true,
                hybridEnabled=true,hybridTcpMode=MqvpnConfig.HybridTcpMode.STREAM,
                wifiPathEnabled=true,cellularPathEnabled=true,ethernetPathEnabled=false,
                cellularPathBackup=false,redundantEnabled=false,
                reconnect=false,killSwitch=false,logLevel=MqvpnConfig.LogLevel.WARN)
                .takeIf{it.hostIdentifierError()==null}
        }catch(_:LinkageError){null}catch(_:Exception){null}
    }

    private suspend fun begin(context:Context,config:MqvpnConfig,excluded:Set<String>):Boolean{
        if(active.value||!canStart(context)||VpnService.prepare(context)!=null)return false
        val allowed=withContext(Dispatchers.IO){runCatching{AppCatalog.candidates(context,excluded)}.getOrNull()}?:return false
        if(!BondingGate.validAllowlist(allowed)||active.value||!canStart(context)||VpnService.prepare(context)!=null)return false
        pending=Request(config,allowed.toMap());active.value=true;failure.value=""
        return try{
            context.startForegroundService(Intent(context,BondingVpnService::class.java));true
        }catch(_:Exception){markStopped();false}
    }

    suspend fun stopAndAwait(context:Context):Boolean{
        pending=null
        if(!active.value)return true
        val stopped=runCatching{context.stopService(Intent(context,BondingVpnService::class.java))}.getOrNull()
        if(stopped==null)return false
        if(!stopped)markStopped()
        return withTimeoutOrNull(5000){running.first{!it}}!=null
    }

    @Composable fun Page(excluded:Set<String>,busy:Boolean){
        val context=LocalContext.current
        val manager=remember(context){MqvpnManager(context.applicationContext)}
        val state by manager.vpnState.collectAsState()
        val paths by manager.paths.collectAsState()
        val negotiated by manager.negotiated.collectAsState()
        val runningNow by running.collectAsState()
        val error by failure.collectAsState()
        val nativeActive by ShieldState.nativeActive.collectAsState()
        val nativeStatus by ShieldState.status.collectAsState()
        val scope=rememberCoroutineScope()
        var link by remember{mutableStateOf("")}
        var prepared by remember{mutableStateOf<MqvpnConfig?>(null)}
        var working by remember{mutableStateOf(false)}
        fun connect(config:MqvpnConfig){
            working=true
            scope.launch{
                try{if(!begin(context.applicationContext,config,excluded))failure.value="Bonding could not start. Stop native routing and check VPN permission."}
                catch(e:CancellationException){throw e}
                catch(_:Exception){failure.value="Bonding could not start."}
                finally{working=false;prepared=null}
            }
        }
        val consent=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
            val config=prepared;prepared=null
            if(result.resultCode==Activity.RESULT_OK&&config!=null)connect(config)
            else {working=false;failure.value="VPN consent not granted."}
        }
        Card(shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)){
            Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text("Single-connection bonding",style=MaterialTheme.typography.titleMedium)
                Text("Experimental • Requires your own mqvpn 0.25-compatible relay with TCP boost enabled. Uses Android VPN consent; your existing native mode remains separate.",style=MaterialTheme.typography.bodySmall)
                Text("Traffic from enabled apps travels through your relay over Wi-Fi and mobile. Excluded and protected apps keep normal routing. No public relay is configured.",style=MaterialTheme.typography.bodySmall)
                if(!runningNow){
                    OutlinedTextField(link,{if(it.length<=8192)link=it},Modifier.fillMaxWidth(),singleLine=true,
                        label={Text("Private mqvpn connection link")},visualTransformation=PasswordVisualTransformation(),
                        enabled=!working)
                    Button(enabled=!working&&!busy&&!nativeActive&&nativeStatus=="Stopped"&&link.isNotBlank(),onClick={
                        val config=parse(link)
                        if(config==null){failure.value="Invalid connection link or missing bonding engine.";return@Button}
                        if(!canStart(context)){failure.value="Stop native routing or the existing VPN first.";return@Button}
                        failure.value="";link=""
                        val request=runCatching{VpnService.prepare(context)}
                        if(request.isFailure){failure.value="Unable to request VPN consent.";return@Button}
                        val intent=request.getOrNull()
                        if(intent==null)connect(config)
                        else {prepared=config;working=true;try{consent.launch(intent)}catch(_:Exception){prepared=null;working=false;failure.value="Unable to open VPN consent."}}
                    },modifier=Modifier.fillMaxWidth()){Text(if(working)"Preparing…" else "Connect")}
                }else{
                    Text(when(state){
                        is MqvpnState.Connected->"Relay connected"
                        is MqvpnState.Error->"Connection failed"
                        is MqvpnState.Reconnecting->"Reconnecting"
                        else->"Connecting or stopping"
                    },style=MaterialTheme.typography.titleLarge)
                    Text("TCP boost: "+(negotiated.hybrid?.name?:"Not confirmed"),style=MaterialTheme.typography.bodyMedium)
                    Text("Reported paths: "+paths.size,style=MaterialTheme.typography.bodyMedium)
                    paths.forEach{p->Text(p.iface+" • ↓ "+TrafficMetrics.bytes(p.bytesRx)+" / ↑ "+TrafficMetrics.bytes(p.bytesTx),style=MaterialTheme.typography.bodySmall)}
                    Text("Multiple path counters are not proof of a single stream using both links. Verify with a controlled single-flow test.",style=MaterialTheme.typography.bodySmall)
                    OutlinedButton(enabled=!working,onClick={working=true;scope.launch{try{if(!stopAndAwait(context))failure.value="Stop not confirmed; retry."}finally{working=false}}},modifier=Modifier.fillMaxWidth()){Text("Disconnect")}
                }
                if(error.isNotEmpty())Text(error,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error)
            }
        }
    }
}
