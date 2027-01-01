package dev.n2k02.nshield

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex

internal data class TransferReading(val bytes:Long,val elapsedMs:Long,val readStartMs:Long=0,val readEndMs:Long=elapsedMs){
    val kbps:Int get()=if(bytes<=0||elapsedMs<=0)0 else (bytes.toDouble()*8/elapsedMs).coerceIn(1.0,10_000_000.0).toInt()
}
internal data class ParallelReading(val wifi:TransferReading,val mobile:TransferReading,val elapsedMs:Long){
    val combinedKbps:Int get()=TransferReading(wifi.bytes+mobile.bytes,elapsedMs).kbps
    val overlapMs:Long get()=(minOf(wifi.readEndMs,mobile.readEndMs)-maxOf(wifi.readStartMs,mobile.readStartMs)).coerceAtLeast(0)
}
internal data class LinkCalibration(val wifiHandle:Long,val mobileHandle:Long,val measuredAt:Long,
    val wifiSolo:TransferReading,val mobileSolo:TransferReading,val parallel:ParallelReading){
    fun usable(wifi:Long,mobile:Long,now:Long):Boolean =
        wifi==wifiHandle&&mobile==mobileHandle&&wifi!=mobile&&now>=measuredAt&&now-measuredAt<=15*60_000L&&
            listOf(wifiSolo,mobileSolo).all{it.bytes==ParallelLinkProbe.PAYLOAD}&&
            listOf(wifiSolo,mobileSolo,parallel.wifi,parallel.mobile).all{it.elapsedMs in 1..15_000}&&
            parallel.wifi.bytes in 262144..(2*ParallelLinkProbe.PAYLOAD-262144)&&
            parallel.mobile.bytes in 262144..(2*ParallelLinkProbe.PAYLOAD-262144)&&
            parallel.wifi.bytes+parallel.mobile.bytes==2*ParallelLinkProbe.PAYLOAD&&
            parallel.elapsedMs in 1..20_000&&parallel.overlapMs in 1..parallel.elapsedMs
    fun weights():IntArray?=NativeCore.calibratedWeights(wifiSolo.kbps,mobileSolo.kbps,parallel.wifi.kbps,parallel.mobile.kbps)
}
internal object ParallelLinkProbe{
    const val PAYLOAD=2L*1024*1024
    private val lock=Mutex()
    @Volatile private var last:LinkCalibration?=null
    fun recent(wifi:Network?,mobile:Network?):LinkCalibration?{
        if(wifi==null||mobile==null)return null
        return last?.takeIf{it.usable(wifi.networkHandle,mobile.networkHandle,SystemClock.elapsedRealtime())}
    }
    private fun valid(c:NetworkCapabilities?,transport:Int)=c!=null&&c.hasTransport(transport)&&
        c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)&&c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
    fun mobileNetwork(cm:ConnectivityManager):Network?=cm.allNetworks.mapNotNull{n->
        cm.getNetworkCapabilities(n)?.takeIf{valid(it,NetworkCapabilities.TRANSPORT_CELLULAR)}?.let{n to it.linkDownstreamBandwidthKbps}
    }.maxByOrNull{it.second}?.first
    /** Explicit user-initiated test. No process-wide binding, no routing writes.
     * Two solo 2 MiB transfers, then a capacity-weighted 4 MiB parallel test. */
    suspend fun run(context:Context):LinkCalibration?{
        if(!lock.tryLock())return null
        try{
            return withContext(Dispatchers.IO){
                val cm=context.getSystemService(ConnectivityManager::class.java)
                val w=cm.activeNetwork?.takeIf{valid(cm.getNetworkCapabilities(it),NetworkCapabilities.TRANSPORT_WIFI)}
                    ?:return@withContext null
                val m=mobileNetwork(cm)?:return@withContext null
                if(w==m)return@withContext null
                fun unchanged()=cm.activeNetwork==w&&valid(cm.getNetworkCapabilities(w),NetworkCapabilities.TRANSPORT_WIFI)&&
                    valid(cm.getNetworkCapabilities(m),NetworkCapabilities.TRANSPORT_CELLULAR)
                val a=transfer(w)?:return@withContext null
                ensureActive();if(!unchanged())return@withContext null
                val b=transfer(m)?:return@withContext null
                ensureActive();if(!unchanged())return@withContext null
                val payload=NativeCore.parallelPayloads(a.kbps,b.kbps,(2*PAYLOAD).toInt())
                    ?.takeIf{it.size==2&&it.all{n->n>=262144}&&it.sumOf{n->n.toLong()}==2*PAYLOAD}?:return@withContext null
                val start=SystemClock.elapsedRealtime()
                val both=coroutineScope{
                    val x=async{transfer(w,payload[0].toLong())}
                    val y=async{transfer(m,payload[1].toLong())}
                    x.await() to y.await()
                }
                ensureActive()
                val end=SystemClock.elapsedRealtime()
                val pw=both.first?:return@withContext null;val pm=both.second?:return@withContext null
                if(!unchanged())return@withContext null
                val result=LinkCalibration(w.networkHandle,m.networkHandle,end,a,b,ParallelReading(pw,pm,(end-start).coerceAtLeast(1)))
                if(!result.usable(w.networkHandle,m.networkHandle,end))return@withContext null
                last=result
                ShieldState.log("Parallel calibration: solo Wi-Fi="+a.kbps+" mobile="+b.kbps+" kbps; parallel Wi-Fi="+pw.kbps+" mobile="+pm.kbps+" combined="+result.parallel.combinedKbps+" kbps overlapMs="+result.parallel.overlapMs)
                result
            }
        }finally{lock.unlock()}
    }
    private suspend fun transfer(network:Network,bytes:Long=PAYLOAD):TransferReading?{
        val start=SystemClock.elapsedRealtime()
        val c=runCatching{network.openConnection(URL("https://speed.cloudflare.com/__down?bytes="+bytes)) as HttpsURLConnection}.getOrNull()?:return null
        return try{
            c.instanceFollowRedirects=false;c.useCaches=false;c.connectTimeout=4000;c.readTimeout=2000
            c.setRequestProperty("Cache-Control","no-cache");c.setRequestProperty("Accept-Encoding","identity");c.setRequestProperty("Connection","close")
            if(c.responseCode!=200||c.contentLengthLong.let{it>=0&&it!=bytes})return null
            val buffer=ByteArray(16384);var received=0L
            var readStarted=0L
            c.inputStream.use{input->
                readStarted=SystemClock.elapsedRealtime()
                while(received<bytes){
                    currentCoroutineContext().ensureActive()
                    if(SystemClock.elapsedRealtime()-start>15000)return null
                    val n=input.read(buffer,0,minOf(buffer.size.toLong(),bytes-received).toInt())
                    if(n<=0)return null
                    received+=n
                }
            }
            val finished=SystemClock.elapsedRealtime()
            val elapsed=(finished-start).coerceAtLeast(1)
            if(elapsed>15000||finished<=readStarted)null else TransferReading(received,elapsed,readStarted,finished)
        }catch(e:CancellationException){throw e}
        catch(_:Exception){null}
        finally{runCatching{c.disconnect()}}
    }
}
