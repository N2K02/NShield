package dev.n2k02.nshield

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.os.Build
import android.os.PowerManager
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
internal data class WifiParallelReading(val solo:TransferReading,val first:TransferReading,val second:TransferReading,
    val elapsedMs:Long,val overlapMs:Long,val workers:Int){
    val combinedKbps get()=TransferReading(first.bytes+second.bytes,elapsedMs).kbps
}
internal object WifiParallelPolicy{
    fun fallback(solo:Long,parallel:Long,overlap:Long,allowed:Boolean):Int{
        if(!allowed||solo !in 1..15000||parallel !in 1..20000||overlap !in 1..parallel)return 0
        return if(solo*100>=parallel*115)2 else 1
    }
    fun workers(solo:Long,parallel:Long,overlap:Long,allowed:Boolean):Int{
        val managed=fallback(solo,parallel,overlap,allowed)
        if(!NativeCore.available)return managed
        val rust=try{NativeCore.wifiWorkers(solo,parallel,overlap,allowed)}catch(_:LinkageError){return managed}
        return if(rust==managed)rust else 0
    }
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
    /** Explicit single-link comparison of equal payloads; 4 MiB total, no
     * background traffic, no process binding and no third-party app socket split.
     * Actual parallel readers are bounded to two independent finite requests. */
    suspend fun runWifi(context:Context):WifiParallelReading?=runSingle(context,SingleLink.WIFI)
    suspend fun runMobile(context:Context):WifiParallelReading?=runSingle(context,SingleLink.MOBILE)
    private suspend fun runSingle(context:Context,link:SingleLink):WifiParallelReading?{
        if(!lock.tryLock())return null
        var token:Long?=null
        try{
            if(CellularAvailability.singleLink(context)!=link||ShieldState.nativeActive.value||SystemRouting(context).pending)return null
            val reservation=ShieldRun.admission.reserve(ShieldRun.enabled.value)?:return null
            token=ShieldRun.admission.claim(reservation,ShieldRun.enabled.value)
            if(token==null){ShieldRun.admission.reject(reservation);return null}
            return withContext(Dispatchers.IO){
                val cm=context.getSystemService(ConnectivityManager::class.java)?:return@withContext null
                val pm=context.getSystemService(PowerManager::class.java)?:return@withContext null
                val w=cm.activeNetwork?:return@withContext null
                val transport=if(link==SingleLink.MOBILE)NetworkCapabilities.TRANSPORT_CELLULAR else NetworkCapabilities.TRANSPORT_WIFI
                fun allowed():Boolean=runCatching{
                    val caps=cm.getNetworkCapabilities(w)
                    ShieldRun.enabled.value&&!ShieldState.nativeActive.value&&!SystemRouting(context).pending&&
                        CellularAvailability.singleLink(context)==link&&cm.activeNetwork==w&&valid(caps,transport)&&
                        (link==SingleLink.MOBILE||caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)==true)&&
                        cm.restrictBackgroundStatus!=ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED&&
                        !pm.isPowerSaveMode&&(Build.VERSION.SDK_INT<29||pm.currentThermalStatus<PowerManager.THERMAL_STATUS_SEVERE)&&
                        AdaptiveLivePolicy.communicationClear(context)
                }.getOrDefault(false)
                if(!allowed())return@withContext null
                val solo=transfer(w,PAYLOAD,::allowed)?:return@withContext null
                ensureActive();if(!allowed())return@withContext null
                val start=SystemClock.elapsedRealtime()
                val (a,b)=coroutineScope{
                    val x=async{transfer(w,PAYLOAD/2,::allowed)}
                    val y=async{transfer(w,PAYLOAD/2,::allowed)}
                    x.await() to y.await()
                }
                ensureActive()
                val first=a?:return@withContext null;val second=b?:return@withContext null
                val elapsed=(SystemClock.elapsedRealtime()-start).coerceAtLeast(1)
                if(solo.bytes!=PAYLOAD||first.bytes+second.bytes!=PAYLOAD||!allowed())return@withContext null
                val overlap=(minOf(first.readEndMs,second.readEndMs)-maxOf(first.readStartMs,second.readStartMs)).coerceAtLeast(0)
                val workers=WifiParallelPolicy.workers(solo.elapsedMs,elapsed,overlap,true)
                if(workers==0)return@withContext null
                WifiParallelReading(solo,first,second,elapsed,overlap,workers).also{r->
                    ShieldState.log(link.name+" owned test: single="+r.solo.kbps+" parallel="+r.combinedKbps+" kbps, overlappingMs="+r.overlapMs+" preferredTestWorkers="+r.workers)
                }
            }
        }finally{
            token?.let{ShieldRun.admission.finish(it)}
            lock.unlock()
            // Resume a later eligible dual session only after this user test ends.
            if(ShieldRun.enabled.value)withContext(NonCancellable+Dispatchers.Main){ShieldRun.request(context)}
        }
    }
    private suspend fun transfer(network:Network,bytes:Long=PAYLOAD,allowed:()->Boolean={true}):TransferReading?{
        if(!allowed())return null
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
                var lastGuard=readStarted-500
                while(received<bytes){
                    currentCoroutineContext().ensureActive()
                    val now=SystemClock.elapsedRealtime()
                    if(now-start>15000)return null
                    if(now-lastGuard>=500){if(!allowed())return null;lastGuard=now}
                    val n=input.read(buffer,0,minOf(buffer.size.toLong(),bytes-received).toInt())
                    if(n<=0)return null
                    received+=n
                }
            }
            val finished=SystemClock.elapsedRealtime()
            val elapsed=(finished-start).coerceAtLeast(1)
            if(elapsed>15000||finished<=readStarted||!allowed())null else TransferReading(received,elapsed,readStarted,finished)
        }catch(e:CancellationException){throw e}
        catch(_:Exception){null}
        finally{runCatching{c.disconnect()}}
    }
}
