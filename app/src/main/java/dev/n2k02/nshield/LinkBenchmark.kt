package dev.n2k02.nshield
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.net.URL
import javax.net.ssl.HttpsURLConnection

internal data class DownloadSample(val bytes:Long,val elapsedMs:Long){
    val mbps:Double get()=TrafficMetrics.mbps(bytes,0,elapsedMs)
}
internal object LinkBenchmark{
    const val SIZE=4*1024*1024
    private fun download(n:Network,url:String):DownloadSample?{
        val c=runCatching{n.openConnection(URL(url)) as HttpsURLConnection}.getOrNull()?:return null
        return try{
            c.instanceFollowRedirects=false;c.useCaches=false;c.connectTimeout=3000;c.readTimeout=3000
            c.setRequestProperty("Range","bytes=0-"+(SIZE-1))
            c.setRequestProperty("Accept-Encoding","identity")
            val start=SystemClock.elapsedRealtime()
            if(c.responseCode !in listOf(200,206))return null
            val bodyStart=SystemClock.elapsedRealtime()
            var total=0L
            c.inputStream.use{input->
                val buffer=ByteArray(32*1024)
                while(total<SIZE&&SystemClock.elapsedRealtime()-start<12_000&&!Thread.currentThread().isInterrupted){
                    val nread=input.read(buffer,0,minOf(buffer.size,SIZE-total.toInt()))
                    if(nread<0)break
                    total+=nread
                }
            }
            if(total!=SIZE.toLong())null else DownloadSample(total,(SystemClock.elapsedRealtime()-bodyStart).coerceAtLeast(1))
        }catch(_:Exception){null}finally{runCatching{c.disconnect()}}
    }
    suspend fun run(c:Context,url:String):String=withContext(Dispatchers.IO){
        if(DnsCatalog.validUrl(url)==null)return@withContext "Enter a valid HTTPS download URL."
        val cm=c.getSystemService(ConnectivityManager::class.java)
        fun find(type:Int)=cm.allNetworks.firstOrNull{n->cm.getNetworkCapabilities(n)?.let{
            it.hasTransport(type)&&it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)&&it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }==true}
        val wifi=find(NetworkCapabilities.TRANSPORT_WIFI)?:return@withContext "Wi-Fi unavailable"
        val mobile=find(NetworkCapabilities.TRANSPORT_CELLULAR)?:return@withContext "Mobile unavailable"
        val start=SystemClock.elapsedRealtime()
        val results=coroutineScope{
            val w=async{runInterruptible{download(wifi,url)}};val m=async{runInterruptible{download(mobile,url)}}
            w.await() to m.await()
        }
        val elapsed=(SystemClock.elapsedRealtime()-start).coerceAtLeast(1)
        val (w,m)=results
        if(w==null||m==null)"Test incomplete. Use a reachable HTTPS file at least 4 MiB in size."
        else "Wi-Fi "+TrafficMetrics.speed(w.mbps)+" • Mobile "+TrafficMetrics.speed(m.mbps)+"\nConcurrent average (including setup): "+TrafficMetrics.speed(TrafficMetrics.mbps(w.bytes+m.bytes,0,elapsed))
    }
}
@Composable internal fun LinkBenchmarkPanel(enabled:Boolean){
    val context=LocalContext.current
    val prefs=remember{context.getSharedPreferences("shield",Context.MODE_PRIVATE)}
    var url by remember{mutableStateOf(prefs.getString("benchmarkUrl","")?:"")}
    var running by remember{mutableStateOf(false)}
    var result by remember{mutableStateOf("")}
    val scope=rememberCoroutineScope()
    var job by remember{mutableStateOf<Job?>(null)}
    LaunchedEffect(enabled){if(!enabled)job?.cancel()}
    SettingsGroup{
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Parallel download sample",style=MaterialTheme.typography.titleMedium)
            Text("Test the same HTTPS file over both physical connections. Uses up to 4 MiB of payload per link, plus protocol overhead. Does not measure other apps or prove their routing.",style=MaterialTheme.typography.bodySmall)
            OutlinedTextField(value=url,onValueChange={if(it.length<=2048)url=it},enabled=!running,label={Text("HTTPS test file URL")},modifier=Modifier.fillMaxWidth(),singleLine=true)
            Button(enabled=running||(enabled&&DnsCatalog.validUrl(url)!=null),onClick={
                if(running)job?.cancel()
                else{prefs.edit().putString("benchmarkUrl",url.trim()).apply();job=scope.launch{
                    running=true;result=""
                    try{result=LinkBenchmark.run(context,url.trim())}finally{running=false}
                }}
            },modifier=Modifier.fillMaxWidth()){Text(if(running)"Cancel test" else "Test both connections")}
            if(!enabled)Text("Start system acceleration with both links first.",style=MaterialTheme.typography.bodySmall)
            if(result.isNotEmpty())Text(result,style=MaterialTheme.typography.bodyMedium)
        }
    }
}
