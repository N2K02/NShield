package dev.n2k02.nshield

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.*
import android.os.*
import kotlinx.coroutines.*
import rikka.shizuku.Shizuku

/** Framework routing, no TUN or VPN. All writes use the existing durable rollback
 * journal. Process death can leave settings changed: the next start restores
 * explicitly instead of silently overwriting an unrelated system policy. */
class NativeRoutingService:Service(){
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val handler=Handler(Looper.getMainLooper())
    private val cm get()=getSystemService(ConnectivityManager::class.java)
    private data class Link(val network:Network,val caps:NetworkCapabilities?=null,val iface:String?=null,val blocked:Boolean=true)
    private var wifi:Link?=null
    private var mobile:Link?=null
    private val leases=mutableListOf<ConnectivityManager.NetworkCallback>()
    private var job:Job?=null
    private var alive=false
    private var ownJournal=false
    private lateinit var routing:SystemRouting
    private val death=Shizuku.OnBinderDeadListener{handler.post{if(alive){ShieldState.notice.value="Shizuku disconnected; restoring routing";job?.cancel()}}}
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        if(intent?.action=="stop"){requestStop();return START_NOT_STICKY}
        if(intent?.action!="automatic"){stopSelf();return START_NOT_STICKY}
        if(job!=null)return START_NOT_STICKY
        try{
            routing=SystemRouting(this)
            val manager=getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel("native_routing","System accelerator",NotificationManager.IMPORTANCE_LOW).apply{
                description="Optional background acceleration status. Turning off this channel does not stop the accelerator."
                setShowBadge(false)
            })
            val stop=PendingIntent.getService(this,15,Intent(this,NativeRoutingService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            startForeground(3,Notification.Builder(this,"native_routing").setSmallIcon(R.drawable.ic_accelerator_notification).setContentTitle("NShield system accelerator")
                .setOnlyAlertOnce(true).setContentText("No VPN • Wi-Fi and mobile data").addAction(Notification.Action.Builder(null,"Stop",stop).build()).setOngoing(true).build())
            check(Build.VERSION.SDK_INT>=33&&routing.permitted&&PrivilegeAudit.authorized()&&!routing.pending)
            check(ShieldState.status.value=="Starting native routing")
            check(NativeCore.available&&NativeCore.startPlanningWorker()){ "Rust planning worker unavailable" }
            ShieldState.log("Rust local planning server started")
            alive=true;ShieldState.nativeActive.value=true
            ShieldState.wifiReady.value=false;ShieldState.mobileReady.value=false
            ShieldState.wifiHealth.value=null;ShieldState.mobileHealth.value=null
            ShieldState.nativeWifi.value=null;ShieldState.nativeMobile.value=null
            ShieldState.frameworkAudit.value=RoutingAuditResult.NOT_CHECKED
            ShieldState.routePlan.value=null;ShieldState.linkActivity.value=LinkActivity("Waiting for traffic",false)
            Shizuku.addBinderDeadListener(death)
            request(NetworkCapabilities.TRANSPORT_WIFI)
            request(NetworkCapabilities.TRANSPORT_CELLULAR)
            job=scope.launch(start=CoroutineStart.UNDISPATCHED){session()}
        }catch(e:Exception){
            ShieldState.notice.value="Could not start system acceleration: "+e.javaClass.simpleName
            ShieldState.log("System accelerator start failed: "+e.javaClass.simpleName);stopSelf()
        }
        return START_NOT_STICKY
    }
    private fun request(transport:Int){
        val isWifi=transport==NetworkCapabilities.TRANSPORT_WIFI
        fun get()=if(isWifi)wifi else mobile
        fun set(l:Link?){if(isWifi)wifi=l else mobile=l}
        val cb=object:ConnectivityManager.NetworkCallback(){
            override fun onAvailable(n:Network){if(alive)set(Link(n))}
            override fun onCapabilitiesChanged(n:Network,c:NetworkCapabilities){if(alive&&get()?.network==n)set(get()?.copy(caps=c))}
            override fun onLinkPropertiesChanged(n:Network,p:LinkProperties){if(alive&&get()?.network==n)set(get()?.copy(iface=p.interfaceName))}
            override fun onBlockedStatusChanged(n:Network,b:Boolean){if(alive&&get()?.network==n)set(get()?.copy(blocked=b))}
            override fun onLost(n:Network){if(alive&&get()?.network==n)set(null)}
        }
        cm.requestNetwork(NetworkRequest.Builder().addTransportType(transport)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(),cb,handler)
        leases.add(cb)
    }
    private fun valid(l:Link?):Link?=l?.takeIf{!it.blocked&&it.caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)==true&&it.caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)}
    private fun defaultWifi()=cm.activeNetwork?.let{cm.getNetworkCapabilities(it)}?.let{
        it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)&&it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)&&it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
    }==true
    private fun hasVpn()=cm.activeNetwork?.let{cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)}==true
    private fun sample(l:Link?):InterfaceSample?{
        val name=l?.iface?:return null
        if(Build.VERSION.SDK_INT<31)return null
        return runCatching{InterfaceSample(name,TrafficStats.getRxBytes(name),TrafficStats.getTxBytes(name),SystemClock.elapsedRealtime())}.getOrNull()
    }
    private fun publishLinks(w:Link?,m:Link?){
        val changed=ShieldState.wifiReady.value!=(w!=null)||ShieldState.mobileReady.value!=(m!=null)
        ShieldState.wifiReady.value=w!=null;ShieldState.mobileReady.value=m!=null
        if(changed)ShieldState.log("System links: Wi-Fi="+(w!=null)+" mobile="+(m!=null))
    }
    private class NetworkInterrupted(message:String):Exception(message)
    private suspend fun restoreOwned():Boolean{
        if(!ownJournal)return !routing.pending
        val result=withContext(NonCancellable+Dispatchers.IO){routing.restore()}
        ShieldState.log(result)
        if(routing.pending){ShieldState.notice.value=result;return false}
        ownJournal=false
        ShieldState.routePlan.value=null
        ShieldState.frameworkAudit.value=RoutingAuditResult.NOT_CHECKED
        return true
    }
    private suspend fun session(){
        var attempts=0
        try{
            while(currentCoroutineContext().isActive){
                try{runCycle();break}
                catch(e:NetworkInterrupted){
                    val restored=restoreOwned()
                    if(!RecoveryPolicy.mayRetry(true,restored,PrivilegeAudit.authorized()&&routing.permitted,currentCoroutineContext().isActive))throw e
                    ShieldState.status.value="Waiting for network recovery"
                    ShieldState.internetHealth.value="Normal routing restored • reconnecting automatically"
                    ShieldState.allocationStatus.value="Waiting for both links"
                    ShieldState.nativeWifi.value=null;ShieldState.nativeMobile.value=null
                    ShieldState.wifiHealth.value=null;ShieldState.mobileHealth.value=null
                    ShieldState.linkActivity.value=LinkActivity("Waiting for both links",false)
                    ShieldState.log("Network interrupted; normal routing restored; automatic retry")
                    delay(RecoveryPolicy.delayMs(attempts))
                    attempts=(attempts+1).coerceAtMost(3)
                }
            }
        }catch(e:CancellationException){throw e}
        catch(e:Exception){ShieldState.notice.value=e.message?.take(180)?:"System accelerator failed";ShieldState.log("System accelerator stopped: "+e.javaClass.simpleName)}
        finally{
            withContext(NonCancellable){
                restoreOwned()
                cleanup();stopSelf()
            }
        }
    }
    private suspend fun runCycle(){
        val wm=InterfaceMeter();val mm=InterfaceMeter();val activity=LinkActivityMeter();val evidence=TrafficEvidence();val trafficWindow=TrafficAuditWindow()
        run{
            val deadline=SystemClock.elapsedRealtime()+25_000
            while(true){
                if(hasVpn())error("Existing VPN takes routing priority")
                if(!PrivilegeAudit.authorized()||!routing.permitted)error("Shizuku authorization unavailable")
                val w=valid(wifi);val m=valid(mobile);publishLinks(w,m)
                if(w!=null&&m!=null&&defaultWifi())break
                if(SystemClock.elapsedRealtime()>=deadline)throw NetworkInterrupted("Both validated networks unavailable")
                ShieldState.status.value="Waiting for Wi-Fi and mobile"
                delay(SamplingPolicy.waitingMs(getSystemService(PowerManager::class.java).isInteractive))
            }
            val wifiBefore=valid(wifi)?.network?:error("Wi-Fi unavailable")
            val mobileBefore=valid(mobile)?.network?:error("Mobile unavailable")
            ShieldState.internetHealth.value="Checking physical networks"
            val healthy=withContext(Dispatchers.IO){
                coroutineScope{
                    val w=async{InternetHealth.measure(wifiBefore)}
                    val m=async{InternetHealth.measure(mobileBefore)}
                    w.await() to m.await()
                }
            }
            ShieldState.wifiHealth.value=healthy.first;ShieldState.mobileHealth.value=healthy.second
            if(!(healthy.first.reachable&&healthy.second.reachable&&defaultWifi()&&valid(wifi)?.network==wifiBefore&&valid(mobile)?.network==mobileBefore))throw NetworkInterrupted("Physical internet check failed; no routing changes made")
            ShieldState.internetHealth.value="Both physical links reachable"
            val nativeBinding=withContext(Dispatchers.IO){
                NativeCore.probeSocketBinding(wifiBefore.networkHandle) to NativeCore.probeSocketBinding(mobileBefore.networkHandle)
            }
            ShieldState.log("Rust native UDP socket binding: Wi-Fi="+nativeBinding.first+" mobile="+nativeBinding.second+" (0=accepted; no traffic sent; not bonding proof)")
            val prefs=getSharedPreferences("shield",Context.MODE_PRIVATE)
            val excluded=prefs.getStringSet("excludedApps",Exclusions.DEFAULT)?.toSet()?:Exclusions.DEFAULT
            // NonCancellable ensures journal ownership is recorded even when Stop
            // arrives during the settings write. No other UI writer is enabled.
            val result=withContext(NonCancellable+Dispatchers.IO){
                if(!routing.pending){val result=routing.applyAutomatic(excluded,true,mobileBefore)
                    ownJournal=routing.pending;result}
                else "Existing policy requires restore."
            }
            ShieldState.log(result)
            check(ownJournal&&routing.journalMatches()){result}
            // AOSP dumpsys exposes the framework's aggregate per-UID preference.
            // This is diagnostic only: never assume an OEM dump format is supported.
            val mobileId=mobileBefore.toString().toIntOrNull()?:-1
            var expected=routing.expectedPolicy()
            ShieldState.allocationStatus.value=if(UsageDemand.allowed(this))"Learning application demand" else "Basic allocation • Usage Access optional"
            ShieldState.status.value="Checking Android routing"
            delay(1000)
            var audit=RoutingAudit.inspect(this,expected,mobileId)
            if(audit.result.unhealthy){
                delay(1000)
                audit=RoutingAudit.inspect(this,expected,mobileId)
            }
            ShieldState.frameworkAudit.value=audit.result
            ShieldState.log("System route audit: "+audit.result.label+" "+audit.detail())
            check(!audit.result.unhealthy){"Android routing verification failed; restoring original routing"}
            val sessionHealth=SessionHealth()
            var nextProbe=SystemClock.elapsedRealtime()+60_000
            var failedChecks=0
            var nextAudit=SystemClock.elapsedRealtime()+if(audit.result==RoutingAuditResult.UNAVAILABLE)600_000 else 180_000
            var auditedMobile=mobileBefore
            var auditedWifi=wifiBefore
            var probedMobile=mobileBefore
            var probedWifi=wifiBefore
            var failedAudits=0
            var nextPolicyCheck=0L
            var nextIdentityCheck=0L
            var nextSummary=0L
            var nextMemory=SystemClock.elapsedRealtime()+30_000
            val liveDemand=LiveDemandMeter()
            var statsAnchor=System.currentTimeMillis()-15*60_000L
            var nextAllocation=SystemClock.elapsedRealtime()+60_000
            var nextMove=0L
            var lastStatsWall=System.currentTimeMillis()
            var lastStatsElapsed=SystemClock.elapsedRealtime()
            var statsNetwork=wifiBefore to mobileBefore
            var pairedIntervals=0L
            var observedIntervals=0L
            var lastCpu=android.os.Process.getElapsedCpuTime()
            var lastCpuAt=SystemClock.elapsedRealtime()
            val power=getSystemService(PowerManager::class.java)
            while(currentCoroutineContext().isActive){
                val defaultCaps=cm.activeNetwork?.let{cm.getNetworkCapabilities(it)}
                if(defaultCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true)error("Another VPN became active")
                val now=SystemClock.elapsedRealtime()
                val interactive=power.isInteractive
                if(now>=nextPolicyCheck){
                    if(!withContext(Dispatchers.IO){PrivilegeAudit.authorized()&&routing.permitted&&routing.journalMatches()})error("System routing authorization or policy changed")
                    nextPolicyCheck=now+5000
                }
                if(now>=nextIdentityCheck){
                    if(!withContext(Dispatchers.IO){routing.ownedAppsStillValid()})error("Assigned app identity changed; restoring original routing")
                    nextIdentityCheck=now+30_000
                }
                val w=valid(wifi);val m=valid(mobile);publishLinks(w,m)
                val both=w!=null&&m!=null&&defaultCaps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)==true&&
                    defaultCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)&&defaultCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                ShieldState.status.value=if(both)"System routing active" else "Recovering network"
                if(!both){ShieldState.internetHealth.value="Checking network recovery";nextProbe=0}
                if(w?.network!=probedWifi||m?.network!=probedMobile)nextProbe=0
                if(sessionHealth.expired(both,now))throw NetworkInterrupted("Default Wi-Fi or mobile link lost")
                if(both&&w!=null&&m!=null&&SystemClock.elapsedRealtime()>=nextProbe){
                    val wifiNetwork=w.network;val mobileNetwork=m.network
                    val good=withContext(Dispatchers.IO){
                        coroutineScope{
                            val a=async{InternetHealth.measure(wifiNetwork)}
                            val b=async{InternetHealth.measure(mobileNetwork)}
                            a.await() to b.await()
                        }
                    }
                    if(valid(wifi)?.network==wifiNetwork&&valid(mobile)?.network==mobileNetwork){
                        probedWifi=wifiNetwork;probedMobile=mobileNetwork
                        ShieldState.wifiHealth.value=good.first;ShieldState.mobileHealth.value=good.second
                        val ok=good.first.reachable&&good.second.reachable
                        failedChecks=if(ok)0 else failedChecks+1
                        ShieldState.internetHealth.value=if(ok)"Both physical links reachable" else "Internet check failed • retrying"
                        ShieldState.log("System physical internet check: "+if(ok)"passed" else "failed")
                        if(failedChecks>=2)throw NetworkInterrupted("Internet reachability check failed")
                    }
                    nextProbe=SystemClock.elapsedRealtime()+SamplingPolicy.probeMs(interactive,failedChecks>0)
                }
                if(both&&w!=null&&m!=null&&(SystemClock.elapsedRealtime()>=nextAudit||auditedMobile!=m.network||auditedWifi!=w.network)){
                    val id=m.network.toString().toIntOrNull()?:-1
                    val currentAudit=RoutingAudit.inspect(this,expected,id)
                    if(valid(wifi)?.network==w.network&&valid(mobile)?.network==m.network){
                        audit=currentAudit
                        ShieldState.frameworkAudit.value=currentAudit.result
                        failedAudits=if(currentAudit.result.unhealthy)failedAudits+1 else 0
                        ShieldState.log("System route audit: "+currentAudit.result.label+" "+currentAudit.detail())
                        if(failedAudits>=2)error("Android routing verification failed; restoring original routing")
                        auditedMobile=m.network;auditedWifi=w.network
                        nextAudit=SystemClock.elapsedRealtime()+if(failedAudits>0)3000 else if(currentAudit.result==RoutingAuditResult.UNAVAILABLE)600_000 else 180_000
                    }
                }
                if(!both||failedChecks>0||failedAudits>0){
                    liveDemand.reset()
                    nextAllocation=now+60_000
                }
                if(both&&w!=null&&m!=null&&interactive&&now>=nextAllocation&&failedChecks==0&&failedAudits==0&&
                    audit.result==RoutingAuditResult.CELLULAR&&ShieldState.wifiHealth.value?.reachable==true&&ShieldState.mobileHealth.value?.reachable==true){
                    nextAllocation=now+120_000
                    val wall=System.currentTimeMillis()
                    if(wall<lastStatsWall||wall-statsAnchor>60*60_000L||now-lastStatsElapsed>180_000L||statsNetwork!=(w.network to m.network)){
                        statsAnchor=wall-15*60_000L;liveDemand.reset();statsNetwork=w.network to m.network
                    }
                    lastStatsWall=wall;lastStatsElapsed=now
                    if(!UsageDemand.allowed(this)){
                        liveDemand.reset()
                        ShieldState.allocationStatus.value="Basic allocation • Usage Access optional"
                    }else{
                    val snapshot=withContext(Dispatchers.IO){
                        val apps=AppCatalog.candidates(this@NativeRoutingService,excluded)
                        val stats=UsageDemand.snapshot(this@NativeRoutingService,apps.keys,statsAnchor,wall)
                        apps to stats
                    }
                    val demand=liveDemand.sample(snapshot.second,snapshot.first)
                    ShieldState.allocationStatus.value=when{
                        snapshot.second==null->"Waiting for Android traffic accounting"
                        demand==null->"Learning application demand"
                        now<nextMove->"Allocation cooldown"
                        else->"Evaluating recent demand"
                    }
                    if(demand!=null&&now>=nextMove&&valid(wifi)?.network==w.network&&valid(mobile)?.network==m.network&&defaultWifi()){
                        val foreground=withContext(Dispatchers.IO){
                            UsageDemand.recentlyForeground(this@NativeRoutingService,snapshot.first,System.currentTimeMillis())
                        }
                        val outcome=if(foreground==null)LiveResult.UNCHANGED else withContext(NonCancellable+Dispatchers.IO){
                            routing.rebalance(excluded,w.network,m.network,demand,foreground,snapshot.first)
                        }
                        ShieldState.allocationStatus.value=if(foreground==null)"Waiting for foreground evidence" else if(outcome==LiveResult.APPLIED)"Allocation updated" else "Current allocation retained"
                        if(outcome==LiveResult.UNSAFE)error("Live allocation policy verification failed; restoring original routing")
                        if(outcome==LiveResult.APPLIED){
                            nextMove=SystemClock.elapsedRealtime()+300_000
                            liveDemand.reset()
                            expected=routing.expectedPolicy()
                            // Verify Android accepted the updated UID preference.
                            delay(1000)
                            var updated=RoutingAudit.inspect(this,expected,m.network.toString().toIntOrNull()?:-1)
                            if(updated.result.unhealthy){delay(1000);updated=RoutingAudit.inspect(this,expected,m.network.toString().toIntOrNull()?:-1)}
                            ShieldState.frameworkAudit.value=updated.result;audit=updated
                            ShieldState.log("System route audit: "+updated.result.label+" "+updated.detail())
                            if(updated.result!=RoutingAuditResult.CELLULAR)error("Live allocation could not be verified; restoring original routing")
                            nextAudit=SystemClock.elapsedRealtime()+180_000
                        }
                    }
                    ShieldState.log("Live allocation: "+ShieldState.allocationStatus.value)
                    }
                }
                val samples=withContext(Dispatchers.IO){sample(w) to sample(m)}
                val wt=wm.sample(samples.first);val mt=mm.sample(samples.second)
                val paired=evidence.sample(if(both)samples.first else null,if(both)samples.second else null)
                if(paired!=null){
                    observedIntervals++;if(paired.bothObserved)pairedIntervals++;trafficWindow.record(paired)
                    if(both&&w!=null&&m!=null&&audit.result==RoutingAuditResult.CELLULAR&&failedChecks==0&&
                        ShieldState.wifiHealth.value?.reachable==true&&ShieldState.mobileHealth.value?.reachable==true){
                        NativeCore.observePlanningWorker(w.network.networkHandle,m.network.networkHandle,SystemClock.elapsedRealtime(),
                            paired.elapsedMs,paired.wifi.rx,paired.wifi.tx,paired.mobile.rx,paired.mobile.tx)
                    }
                }
                ShieldState.nativeWifi.value=wt;ShieldState.nativeMobile.value=mt
                val previous=ShieldState.linkActivity.value
                val current=activity.sample(if(both)wt?.totalBytes else null,if(both)mt?.totalBytes else null,SystemClock.elapsedRealtime())
                ShieldState.linkActivity.value=current
                if(previous.label!=current.label)ShieldState.log("System link activity: "+current.label)
                if(SystemClock.elapsedRealtime()>=nextSummary){
                    ShieldState.log("System traffic: wifi rx="+(wt?.rxBytes?:-1)+" tx="+(wt?.txBytes?:-1)+" mobile rx="+(mt?.rxBytes?:-1)+" tx="+(mt?.txBytes?:-1)+" bytes; "+current.label)
                    val plan=ShieldState.routePlan.value
                    if(plan!=null)ShieldState.log("System allocation: mobile="+plan.mobile+" default="+plan.defaultRoute+" eligible="+plan.apps.size+" demandPermille="+(DemandForecast.mobileSharePermille(plan.apps)?:-1)+" method="+plan.method)
                    val totals=trafficWindow.take()
                    ShieldState.log("System evidence: paired="+pairedIntervals+"/"+observedIntervals+" intervals; observedMs="+totals.durationMs+" screenOn="+interactive+" audit="+audit.result.name+" "+audit.detail())
                    ShieldState.log("System paired traffic: observedMs="+totals.durationMs+" wifi rx="+totals.wifiRx+" tx="+totals.wifiTx+" mobile rx="+totals.mobileRx+" tx="+totals.mobileTx+" bytes")
                    pairedIntervals=0;observedIntervals=0
                    nextSummary=SystemClock.elapsedRealtime()+30_000
                }
                if(SystemClock.elapsedRealtime()>=nextMemory){
                    val pss=withContext(Dispatchers.IO){android.os.Debug.getPss()}
                    val rt=Runtime.getRuntime()
                    val cpuAt=SystemClock.elapsedRealtime();val cpu=android.os.Process.getElapsedCpuTime()
                    val cpuPct=if(cpuAt>lastCpuAt&&cpu>=lastCpu)100.0*(cpu-lastCpu)/(cpuAt-lastCpuAt) else 0.0
                    ShieldState.log("System resource: PSS KiB="+pss+" heap KiB="+((rt.totalMemory()-rt.freeMemory())/1024)+" nativeHeap KiB="+(android.os.Debug.getNativeHeapAllocatedSize()/1024)+" CPU%="+String.format(java.util.Locale.ROOT,"%.2f",cpuPct)+" screenOn="+interactive)
                    lastCpuAt=cpuAt;lastCpu=cpu;nextMemory=cpuAt+SamplingPolicy.memoryMs(interactive)
                }
                delay(SamplingPolicy.delayMs(interactive,!both||failedChecks>0||failedAudits>0))
            }
        }
    }
    private fun cleanup(){
        alive=false
        if(NativeCore.available)NativeCore.stopPlanningWorker()
        runCatching{Shizuku.removeBinderDeadListener(death)}
        leases.forEach{runCatching{cm.unregisterNetworkCallback(it)}};leases.clear()
        wifi=null;mobile=null
        ShieldState.nativeActive.value=false;ShieldState.wifiReady.value=false;ShieldState.mobileReady.value=false
        ShieldState.nativeWifi.value=null;ShieldState.nativeMobile.value=null
        ShieldState.routePlan.value=null;ShieldState.linkActivity.value=LinkActivity("Waiting for traffic",false)
        ShieldState.internetHealth.value="Not checked"
        ShieldState.allocationStatus.value="Not started"
        ShieldState.frameworkAudit.value=RoutingAuditResult.NOT_CHECKED
        ShieldState.status.value="Stopped"
        ShieldState.wifiHealth.value=null;ShieldState.mobileHealth.value=null
        stopForeground(STOP_FOREGROUND_REMOVE)
    }
    private fun requestStop(){
        ShieldState.log("System accelerator stop requested")
        if(job==null){cleanup();stopSelf();return}
        ShieldState.status.value="Stopping system routing"
        job?.cancel()
    }
    override fun onDestroy(){
        if(alive)requestStop()
        else if(job==null)cleanup()
        // The session's non-cancellable finally releases leases and restores the
        // journal. Do not publish Stopped before that work completes.
        super.onDestroy()
    }
}
