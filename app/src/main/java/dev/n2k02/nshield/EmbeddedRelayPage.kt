package dev.n2k02.nshield

import android.content.Intent
import android.app.Activity
import android.graphics.Bitmap
import android.view.WindowManager
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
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
    var showingQr by remember{mutableStateOf(false)}
    var qr by remember{mutableStateOf<Bitmap?>(null)}
    LaunchedEffect(showingQr,profile){
        qr=null
        if(showingQr&&profile!=null){
            try{
                qr=withContext(Dispatchers.IO){
                    val file=profile?:error("No profile")
                    require(file.length() in 1..65536)
                    val raw=file.readBytes()
                    val encoded=try{PairingQr.encode(raw)}finally{raw.fill(0)}
                    val matrix=QRCodeWriter().encode(encoded,BarcodeFormat.QR_CODE,768,768,
                        mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,EncodeHintType.MARGIN to 4))
                    val pixels=IntArray(matrix.width*matrix.height){i->if(matrix[i%matrix.width,i/matrix.width])android.graphics.Color.BLACK else android.graphics.Color.WHITE}
                    Bitmap.createBitmap(pixels,matrix.width,matrix.height,Bitmap.Config.ARGB_8888)
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){showingQr=false;ShieldState.notice.value="QR unavailable. Export pairing file instead."}
        }
    }
    if(showingQr&&active){
        val window=(context as? Activity)?.window
        DisposableEffect(window){
            val already=window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_SECURE)!=0
            window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            onDispose{if(!already)window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)}
        }
        AlertDialog(onDismissRequest={showingQr=false},title={Text("Scan to pair")},
            text={Column{
                qr?.let{Image(it.asImageBitmap(),"Secret relay pairing QR",Modifier.fillMaxWidth().aspectRatio(1f))}
                Text("Only show this secret code to your own client phone. Do not photograph or share it.")
            }},confirmButton={TextButton(onClick={showingQr=false}){Text("Close")}})
    }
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
                Button(enabled=profile!=null&&!exporting,onClick={showingQr=true},modifier=Modifier.fillMaxWidth()){Text("Show pairing QR")}
                FilledTonalButton(enabled=profile!=null&&!exporting,onClick={export.launch("nshield.nshield-pairing.json")},modifier=Modifier.fillMaxWidth()){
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
            Text("Import the exported secret file on the other phone in Bonding lab. Both physical networks must be able to reach this phone. The paired client can use experimental public IPv4 TCP/UDP internet forwarding. Private destinations and IPv6 are not supported.",style=MaterialTheme.typography.bodySmall)
        }
    }
}
