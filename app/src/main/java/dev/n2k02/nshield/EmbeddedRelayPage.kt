package dev.n2k02.nshield

import android.content.Intent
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
internal fun EmbeddedRelayPage(editable:Boolean,onStop:()->Unit){
    val context=LocalContext.current
    val active by ShieldState.embeddedRelayActive.collectAsState()
    val status by ShieldState.embeddedRelayStatus.collectAsState()
    val profile by ShieldState.embeddedRelayProfile.collectAsState()
    val scope=rememberCoroutineScope()
    var exporting by remember{mutableStateOf(false)}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")){uri->
        val file=profile
        if(uri!=null&&file!=null&&!exporting){
            exporting=true
            scope.launch{
                try{
                    withContext(Dispatchers.IO){context.contentResolver.openOutputStream(uri,"wt")?.use{out->file.inputStream().use{it.copyTo(out)}}?:error("File unavailable")}
                    ShieldState.notice.value="Pairing file saved. Transfer privately and delete the exported copy after import."
                }catch(e:CancellationException){throw e}
                catch(_:Exception){ShieldState.notice.value="Could not export relay pairing."}
                finally{exporting=false}
            }
        }
    }
    Card(shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)){
        Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text("Relay server",style=MaterialTheme.typography.titleLarge)
            Text(if(active)status else "Ready to start",style=MaterialTheme.typography.titleMedium)
            Text("This phone creates its own trusted credentials and runs the private Rust test server. No paid provider, manual IP, ports or certificate setup.")
            if(active){
                Button(enabled=profile!=null&&!exporting,onClick={export.launch("nshield.nshield-pairing.json")},modifier=Modifier.fillMaxWidth()){
                    Text(if(exporting)"Exporting…" else "Export pairing file")
                }
                FilledTonalButton(onClick=onStop,modifier=Modifier.fillMaxWidth()){Text("Stop relay")}
            }else{
                Button(enabled=editable,onClick={
                    if(ShieldState.status.value=="Stopped"&&!SystemRouting(context).pending){
                        ShieldState.embeddedRelayActive.value=true
                        ShieldState.status.value="Starting relay server"
                        ShieldState.embeddedRelayStatus.value="Starting"
                        try{context.startForegroundService(Intent(context,EmbeddedRelayService::class.java).setAction("start"))}
                        catch(_:Exception){
                            ShieldState.embeddedRelayActive.value=false;ShieldState.status.value="Stopped"
                            ShieldState.embeddedRelayStatus.value="Stopped";ShieldState.notice.value="Could not start relay."
                        }
                    }
                },modifier=Modifier.fillMaxWidth()){Text("Start relay")}
            }
            Text("Import the exported secret file on the other phone in Bonding lab. Both physical networks must be able to reach this phone. The test endpoint handles private ICMP and UDP echo only; it is not an internet exit yet.",style=MaterialTheme.typography.bodySmall)
        }
    }
}
