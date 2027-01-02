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
    val bodyMs:Long get()=(readEndMs-readStartMs).takeIf{it in 1..elapsedMs}?:0
}
internal data class ParallelReading(val wifi:TransferReading,val mobile:TransferReading,val elapsedMs:Long){
    val combinedKbps:Int get()=TransferReading(wifi.bytes+mobile.bytes,elapsedMs).kbps
    // Both contributions use the entire parallel phase, including waiting for
    // the other link. Independently timed rates cannot be added.
    val wifiContributionKbps:Int get()=TransferReading(wifi.bytes,elapsedMs).kbps
    val mobileContributionKbps:Int get()=TransferReading(mobile.bytes,elapsedMs).kbps
    val overlapMs:Long get()=(minOf(wifi.readEndMs,mobile.readEndMs)-maxOf(wifi.readStartMs,mobile.readStartMs)).coerceAtLeast(0)
}
internal data class LinkCalibration(val wifiHandle:Long,val mobileHandle:Long,val measuredAt:Long,
    val wifiSolo:TransferReading,val mobileSolo:TransferReading,val parallel:ParallelReading,
    val wifiUpload:TransferReading?=null,val mobileUpload:TransferReading?=null){
    fun uploadRates():IntArray? {
        val w=wifiUpload?:return null
        val m=mobileUpload?:return null
        if(listOf(w,m).any{it.bytes!=ParallelLinkProbe.UPLOAD_PAYLOAD||it.elapsedMs !in 1..15_000})return null
        return intArrayOf(w.kbps,m.kbps).takeIf{it.all{v->v>0}}
    }
    fun usable(wifi:Long,mobile:Long,now:Long):Boolean =
        wifi==wifiHandle&&mobile==mobileHandle&&wifi!=mobile&&now>=measuredAt&&now-measuredAt<=15*60_000L&&
            listOf(wifiSolo,mobileSolo).all{it.bytes==ParallelLinkProbe.PAYLOAD}&&
            listOf(wifiSolo,mobileSolo,parallel.wifi,parallel.mobile).all{it.elapsedMs in 1..15_000}&&
            parallel.wifi.bytes in 262144..(ParallelLinkProbe.PAYLOAD-262144)&&
            parallel.mobile.bytes in 262144..(ParallelLinkProbe.PAYLOAD-262144)&&
            parallel.wifi.bytes+parallel.mobile.bytes==ParallelLinkProbe.PAYLOAD&&
            parallel.elapsedMs in 1..20_000&&parallel.overlapMs in 1..parallel.elapsedMs
    fun weights():IntArray?=NativeCore.calibratedWeights(wifiSolo.kbps,mobileSolo.kbps,parallel.wifiContributionKbps,parallel.mobileContributionKbps)
    val parallelGainPercent:Double get(){
        val best=maxOf(wifiSolo.kbps,mobileSolo.kbps)
        return if(best>0&&parallel.wifi.bytes+parallel.mobile.bytes==wifiSolo.bytes&&wifiSolo.bytes==mobileSolo.bytes)
            (parallel.combinedKbps.toDouble()/best-1)*100 else Double.NaN
    }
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
    const val UPLOAD_PAYLOAD=256L*1024
    private val lock=Mutex()
    private val generation=java.util.concurrent.atomic.AtomicLong(0)
    fun trafficGeneration()=generation.get()
    fun testing()=generation.get()%2L!=0L
    val automaticStatus=kotlinx.coroutines.flow.MutableStateFlow("Waiting for capacity evidence")
    private val budgetLock=Any()
    private fun reserveAutomatic(c:Context):Boolean=synchronized(budgetLock){
        val prefs=c.getSharedPreferences("automatic_calibration",Context.MODE_PRIVATE)
        val now=System.currentTimeMillis()
        val start=prefs.getLong("window",0L)
        val count=prefs.getInt("attempts",0)
        val last=prefs.getLong("last",0L)
        val reservation=AutoCalibrationBudget.reserve(now,start,count,last)?:return@synchronized false
        prefs.edit().putLong("window",reservation.start).putInt("attempts",reservation.count)
            .putLong("last",now).commit()
    }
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
    /** Manual or engine-requested test, exact leased networks only for automatic.
     * No process-wide binding or routing writes. Budget charged before sending.
     * Two solo 2 MiB downloads, an equal-sized 2 MiB parallel download and two 256 KiB uploads. */
    suspend fun run(context:Context,automatic:Boolean=false,expectedWifi:Network?=null,expectedMobile:Network?=null,
                    sessionAllowed:()->Boolean={true}):LinkCalibration?{
        if(!lock.tryLock())return null
        var probeStarted=false
        try{
            return withContext(Dispatchers.IO){
                val cm=context.getSystemService(ConnectivityManager::class.java)
                val w=cm.activeNetwork?.takeIf{valid(cm.getNetworkCapabilities(it),NetworkCapabilities.TRANSPORT_WIFI)}
                    ?:return@withContext null
                val m=expectedMobile?:mobileNetwork(cm)?:return@withContext null
                if(w==m||expectedWifi!=null&&w!=expectedWifi)return@withContext null
                val power=context.getSystemService(PowerManager::class.java)?:return@withContext null
                val load=if(automatic)CalibrationLoadGuard(context) else null
                fun loadClear():Boolean {
                    val reason=load?.check()?:CalibrationLoadBlocker.NONE
                    if(reason==CalibrationLoadBlocker.NONE)return true
                    val message="Automatic calibration deferred: "+reason.detail
                    if(automaticStatus.value!=message){
                        automaticStatus.value=message
                        ShieldState.log(message)
                    }
                    return false
                }
                fun unchanged()=runCatching{
                    sessionAllowed()&&ShieldState.nativeActive.value&&ShieldState.frameworkAudit.value==RoutingAuditResult.CELLULAR&&
                    cm.activeNetwork==w&&valid(cm.getNetworkCapabilities(w),NetworkCapabilities.TRANSPORT_WIFI)&&
                    valid(cm.getNetworkCapabilities(m),NetworkCapabilities.TRANSPORT_CELLULAR)&&
                    AdaptiveLivePolicy.permitted(context,w,m)&&
                    (!automatic||power.isInteractive&&Build.VERSION.SDK_INT>=29&&power.currentThermalStatus<PowerManager.THERMAL_STATUS_MODERATE&&loadClear())
                }.getOrDefault(false)
                // Preflight only: no transfer and no budget consumption when load is high.
                // Scheduler latency is a fallback signal, not a CPU utilization estimate.
                if(load!=null)load.prepare()
                if(!unchanged())return@withContext null
                if(automatic){
                    if(!reserveAutomatic(context)){
                        automaticStatus.value="Automatic calibration cooling down or data budget reached"
                        return@withContext null
                    }
                    automaticStatus.value="Automatically measuring both links"
                    ShieldState.log("Auto calibration started: missing directional capacity; max 6.5 MiB payload")
                }
                generation.incrementAndGet();probeStarted=true
                val a=transfer(w,PAYLOAD,::unchanged)?:return@withContext null
                ensureActive();if(!unchanged())return@withContext null
                val b=transfer(m,PAYLOAD,::unchanged)?:return@withContext null
                ensureActive();if(!unchanged())return@withContext null
                val total=PAYLOAD.toInt()
                val payload=NativeCore.deadlinePayloads(total,a.elapsedMs.toInt(),a.bodyMs.toInt(),
                    b.elapsedMs.toInt(),b.bodyMs.toInt(),total)
                    ?.takeIf{it.size==2&&it.all{n->n>=262144}&&it.sumOf{n->n.toLong()}==PAYLOAD}?:return@withContext null
                ShieldState.log("Calibration deadline split: Wi-Fi="+payload[0]+" mobile="+payload[1]+" bytes; equal solo/parallel payload="+total)
                val start=SystemClock.elapsedRealtime()
                val both=coroutineScope{
                    val x=async{transfer(w,payload[0].toLong(),::unchanged)}
                    val y=async{transfer(m,payload[1].toLong(),::unchanged)}
                    x.await() to y.await()
                }
                ensureActive()
                val end=SystemClock.elapsedRealtime()
                val pw=both.first?:return@withContext null;val pm=both.second?:return@withContext null
                if(!unchanged())return@withContext null
                val upW=upload(w,::unchanged)
                ensureActive();if(!unchanged())return@withContext null
                val upM=upload(m,::unchanged)
                ensureActive();if(!unchanged())return@withContext null
                val measured=SystemClock.elapsedRealtime()
                val result=LinkCalibration(w.networkHandle,m.networkHandle,measured,a,b,ParallelReading(pw,pm,(end-start).coerceAtLeast(1)),upW,upM)
                if(!result.usable(w.networkHandle,m.networkHandle,measured))return@withContext null
                last=result
                if(automatic)automaticStatus.value=if(result.uploadRates()!=null)"Automatic directional calibration measured" else "Download calibration measured; upload evidence unavailable"
                ShieldState.log("Calibration upload: Wi-Fi="+(upW?.kbps?:0)+" mobile="+(upM?.kbps?:0)+" kbps; own acknowledged HTTPS transfers")
                ShieldState.log("Parallel calibration: solo Wi-Fi="+a.kbps+" mobile="+b.kbps+" kbps; parallel Wi-Fi="+pw.kbps+" mobile="+pm.kbps+" combined="+result.parallel.combinedKbps+" kbps overlapMs="+result.parallel.overlapMs)
                ShieldState.log("Calibration shared window: Wi-Fi="+result.parallel.wifiContributionKbps+
                    " mobile="+result.parallel.mobileContributionKbps+" kbps; gainVsFastestSoloPct="+
                    String.format(java.util.Locale.ROOT,"%.1f",result.parallelGainPercent))
                result
            }
        }finally{
            if(automatic&&automaticStatus.value=="Automatically measuring both links")automaticStatus.value="Calibration interrupted or incomplete; retry after cooldown"
            if(probeStarted)generation.incrementAndGet()
            lock.unlock()
        }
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
                        DataSaverState.fromStatus(cm.restrictBackgroundStatus)==DataSaverState.OFF&&
                        !pm.isPowerSaveMode&&(Build.VERSION.SDK_INT<29||pm.currentThermalStatus<PowerManager.THERMAL_STATUS_SEVERE)&&
                        AdaptiveLivePolicy.communicationClear(context)&&cm.defaultProxy==null&&
                        cm.allNetworks.none{cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true}&&
                        cm.getLinkProperties(w)?.let{it.httpProxy==null}==true&&
                        (link!=SingleLink.MOBILE||caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)==true)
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
    /** End-to-end acknowledged POST goodput, not socket-buffer enqueue speed.
     * Fixed small synthetic payload; no user data. */
    private suspend fun upload(network:Network,allowed:()->Boolean):TransferReading?{
        if(!allowed())return null
        val start=SystemClock.elapsedRealtime()
        val c=runCatching{network.openConnection(URL("https://speed.cloudflare.com/__up")) as HttpsURLConnection}.getOrNull()?:return null
        return try{
            c.instanceFollowRedirects=false;c.useCaches=false;c.connectTimeout=4000;c.readTimeout=2000
            c.requestMethod="POST";c.doOutput=true;c.setFixedLengthStreamingMode(UPLOAD_PAYLOAD)
            c.setRequestProperty("Content-Type","application/octet-stream");c.setRequestProperty("Connection","close")
            val buffer=ByteArray(8192)
            c.outputStream.use{out->
                var sent=0L
                var lastGuard=start-500
                while(sent<UPLOAD_PAYLOAD){
                    currentCoroutineContext().ensureActive()
                    val now=SystemClock.elapsedRealtime()
                    if(now-start>15_000)return null
                    if(now-lastGuard>=500){if(!allowed())return null;lastGuard=now}
                    val len=minOf(buffer.size.toLong(),UPLOAD_PAYLOAD-sent).toInt()
                    out.write(buffer,0,len);sent+=len
                }
            }
            if(c.responseCode !in 200..299||!allowed())return null
            val elapsed=SystemClock.elapsedRealtime()-start
            if(elapsed !in 1..15_000)null else TransferReading(UPLOAD_PAYLOAD,elapsed)
        }catch(e:CancellationException){throw e}
        catch(_:Exception){null}
        finally{runCatching{c.disconnect()}}
    }
    private suspend fun transfer(network:Network,bytes:Long=PAYLOAD,allowed:()->Boolean={true}):TransferReading?{
        if(!allowed())return null
        val start=SystemClock.elapsedRealtime()
        val c=runCatching{network.openConnection(URL("https://speed.cloudflare.com/__down?bytes="+bytes)) as HttpsURLConnection}.getOrNull()?:return null
        return try{
            c.instanceFollowRedirects=false;c.useCaches=false;c.connectTimeout=4000;c.readTimeout=2000
            c.setRequestProperty("Cache-Control","no-cache");c.setRequestProperty("Accept-Encoding","identity");c.setRequestProperty("Connection","close")
            if(c.responseCode!=200||c.contentLengthLong.let{it>=0&&it!=bytes}||
                c.contentEncoding?.let{!it.equals("identity",true)}==true)return null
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
                // When the server does not declare a length, reject an overlong
                // body instead of accepting an arbitrary prefix as an exact test.
                if(c.contentLengthLong<0&&input.read()!=-1)return null
            }
            val finished=SystemClock.elapsedRealtime()
            val elapsed=(finished-start).coerceAtLeast(1)
            if(elapsed>15000||finished<=readStarted||!allowed())null else TransferReading(received,elapsed,readStarted,finished)
        }catch(e:CancellationException){throw e}
        catch(_:Exception){null}
        finally{runCatching{c.disconnect()}}
    }
}
