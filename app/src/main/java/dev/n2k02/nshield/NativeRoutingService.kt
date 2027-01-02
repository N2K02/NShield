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
    @Volatile private var wifi:Link?=null
    @Volatile private var mobile:Link?=null
    private val leases=mutableListOf<ConnectivityManager.NetworkCallback>()
    private var job:Job?=null
    private var alive=false
    private var ownJournal=false
    private var stopReason:String?=null
    private var admissionToken:Long?=null
    private lateinit var routing:SystemRouting
    private val death=Shizuku.OnBinderDeadListener{handler.post{if(alive){ShieldState.notice.value="Shizuku disconnected; restoring routing";job?.cancel()}}}
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        ShieldRun.init(this)
        if(intent?.action=="stop"){ShieldRun.set(this,false);requestStop();return START_NOT_STICKY}
        if(job!=null)return START_STICKY
        if(intent!=null&&intent.action!="automatic"||!ShieldRun.enabled.value){stopSelf();return START_NOT_STICKY}
        val queued=intent?.getLongExtra(ShieldRun.EXTRA_TOKEN,-1L)?.takeIf{it>0}
        if(intent!=null&&queued==null){stopSelf();return START_NOT_STICKY}
        val token=ShieldRun.admission.claim(queued,ShieldRun.enabled.value)?:run{stopSelf();return START_NOT_STICKY}
        admissionToken=token
        ShieldState.status.value="Starting native routing"
        try{
            routing=SystemRouting(this)
            val mode=CellularAvailability.refresh(this)
            val startPath=cellularStartPath(mode,routing.pending,ShieldState.singleLink.value)
            val manager=getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel("native_routing","System accelerator",NotificationManager.IMPORTANCE_LOW).apply{
                description="Optional background acceleration status. Turning off this channel does not stop the accelerator."
                setShowBadge(false)
            })
            val stop=PendingIntent.getService(this,15,Intent(this,NativeRoutingService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            startForeground(3,Notification.Builder(this,"native_routing").setSmallIcon(R.drawable.ic_accelerator_notification).setContentTitle("NShield system accelerator")
                .setOnlyAlertOnce(true).setContentText(if(startPath==CellularStartPath.DUAL)"No VPN • Wi-Fi and mobile data" else "Restoring original routing").addAction(Notification.Action.Builder(null,"Stop",stop).build()).setOngoing(true).build())
            if(startPath!=CellularStartPath.DUAL){
                // Recheck queued/sticky starts against current hardware/SIM/data state.
                // Existing journals may require restoration, but never acquire either link here.
                if(startPath==CellularStartPath.PASSIVE){cleanup();stopSelf();return START_NOT_STICKY}
                check(Build.VERSION.SDK_INT>=33&&routing.permitted&&PrivilegeAudit.authorized()&&
                    AdaptiveLivePolicy.communicationClear(this))
                alive=true;ShieldState.nativeActive.value=true
                ShieldState.status.value="Restoring original routing"
                job=scope.launch(start=CoroutineStart.UNDISPATCHED){
                    try{
                        val result=withContext(NonCancellable+Dispatchers.IO){routing.restore()}
                        ShieldState.log(result)
                    }catch(e:CancellationException){throw e}
                    catch(_:Exception){ShieldState.notice.value="Original routing restore incomplete. Use Restore to retry."}
                    finally{withContext(NonCancellable){cleanup();stopSelf()}}
                }
                return START_NOT_STICKY
            }
            check(Build.VERSION.SDK_INT>=33&&routing.permitted&&PrivilegeAudit.authorized())
            check(ShieldRun.enabled.value&&ShieldState.status.value=="Starting native routing")
            check(NativeCore.available){ "Rust planning worker unavailable" }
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
            ShieldState.log("System accelerator start failed: "+e.javaClass.simpleName)
            cleanup();stopSelf();return START_NOT_STICKY
        }
        return START_STICKY
    }
    private fun request(transport:Int){
        if(transport==NetworkCapabilities.TRANSPORT_CELLULAR&&!CellularAvailability.refresh(this).dualEligible)
            throw NetworkInterrupted("Cellular unavailable before acquisition")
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
            // Process replacement or sticky restart may leave a durable old owned journal.
            // Restore only if the existing journal and setting still match. No new route before proof.
            if(routing.pending){
                if(!AdaptiveLivePolicy.communicationClear(this))error("Restore pending: active communication protected")
                val restored=withContext(NonCancellable+Dispatchers.IO){routing.restore()}
                ShieldState.log(restored)
                if(routing.pending)error("Restore required before another start")
            }
            while(currentCoroutineContext().isActive&&ShieldRun.enabled.value){
                if(!CellularAvailability.refresh(this).dualEligible||ShieldState.singleLink.value!=SingleLink.NONE)break
                try{runCycle();break}
                catch(e:NetworkInterrupted){
                    val restored=restoreOwned()
                    // SIM removal/user data OFF/unknown never retries a cellular lease.
                    if(restored&&(!CellularAvailability.refresh(this).dualEligible||ShieldState.singleLink.value!=SingleLink.NONE))break
                    if(!RecoveryPolicy.mayRetry(true,restored,PrivilegeAudit.authorized()&&routing.permitted,currentCoroutineContext().isActive&&ShieldRun.enabled.value)||attempts>=4)throw e
                    ShieldState.status.value="Waiting for network recovery"
                    ShieldState.internetHealth.value="Normal routing restored • reconnecting automatically"
                    ShieldState.allocationStatus.value="Waiting for both links"
                    ShieldState.nativeWifi.value=null;ShieldState.nativeMobile.value=null
                    ShieldState.wifiHealth.value=null;ShieldState.mobileHealth.value=null
                    ShieldState.linkActivity.value=LinkActivity("Waiting for both links",false)
                    ShieldState.log("Network interrupted; normal routing restored; automatic retry")
                    delay(RecoveryPolicy.delayMs(attempts))
                    attempts++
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
            // Do not retain a Rust worker during network acquisition or policy waits.
            val blocker=withContext(Dispatchers.IO){AdaptiveLivePolicy.blocker(this@NativeRoutingService,wifiBefore,mobileBefore)}
            if(blocker!=RoutingBlocker.NONE){stopReason=blocker.detail;error(blocker.detail)}
            check(NativeCore.startPlanningWorker()){ "Rust planning worker unavailable" }
            ShieldState.log("Rust local planning server started")
            val nativeBinding=withContext(Dispatchers.IO){
                NativeCore.probeSocketBinding(wifiBefore.networkHandle) to NativeCore.probeSocketBinding(mobileBefore.networkHandle)
            }
            ShieldState.log("Rust native UDP socket binding: Wi-Fi="+nativeBinding.first+" mobile="+nativeBinding.second+" (0=accepted; no traffic sent; not bonding proof)")
            val prefs=getSharedPreferences("shield",Context.MODE_PRIVATE)
            val excluded=prefs.getStringSet("excludedApps",Exclusions.DEFAULT)?.toSet()?:Exclusions.DEFAULT
            // NonCancellable ensures journal ownership is recorded even when Stop
            // arrives during the settings write. No other UI writer is enabled.
            val result=withContext(NonCancellable+Dispatchers.IO){
                if(ShieldRun.enabled.value&&!routing.pending){val result=routing.applyAutomatic(excluded,true,mobileBefore)
                    ownJournal=routing.pending;result}
                else "Existing policy requires restore."
            }
            ShieldState.log(result)
            if(!ownJournal)stopReason=result
            check(ownJournal&&routing.journalMatches()){result}
            // AOSP dumpsys exposes the framework's aggregate per-UID preference.
            // This is diagnostic only: never assume an OEM dump format is supported.
            val mobileId=mobileBefore.toString().toIntOrNull()?:-1
            var expected=routing.expectedPolicy()
            ShieldState.allocationStatus.value=if(UsageDemand.allowed(this))"Learning application demand" else "Waiting for foreground evidence"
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
            val allocation=AllocationCycle(wifiBefore,mobileBefore)
            var probeGeneration=ParallelLinkProbe.trafficGeneration()
            var pairedIntervals=0L
            var observedIntervals=0L
            var lastCpu=android.os.Process.getElapsedCpuTime()
            var lastCpuAt=SystemClock.elapsedRealtime()
            val power=getSystemService(PowerManager::class.java)
            while(currentCoroutineContext().isActive&&ShieldRun.enabled.value){
                val defaultCaps=cm.activeNetwork?.let{cm.getNetworkCapabilities(it)}
                if(defaultCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true)error("Another VPN became active")
                val now=SystemClock.elapsedRealtime()
                val interactive=power.isInteractive
                if(now>=nextPolicyCheck){
                    if(!withContext(Dispatchers.IO){CellularAvailability.refresh(this@NativeRoutingService).dualEligible&&ShieldState.singleLink.value==SingleLink.NONE})
                        throw NetworkInterrupted("Dual connection unavailable; restoring original routing")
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
                val allocated=allocation.evaluate(w,m,now,interactive,both,failedChecks==0&&failedAudits==0,
                    audit.result==RoutingAuditResult.CELLULAR,excluded)
                if(allocated!=null){expected=allocated.first;audit=allocated.second;nextAudit=SystemClock.elapsedRealtime()+180_000}
                val beforeSample=ParallelLinkProbe.trafficGeneration()
                val samples=withContext(Dispatchers.IO){sample(w) to sample(m)}
                val afterSample=ParallelLinkProbe.trafficGeneration()
                val probeContaminated=beforeSample!=probeGeneration||afterSample!=beforeSample||afterSample%2L!=0L
                probeGeneration=afterSample
                if(probeContaminated){wm.sample(null);mm.sample(null);evidence.sample(null,null);trafficWindow.take();pairedIntervals=0;observedIntervals=0;allocation.invalidateObservation()}
                val wt=wm.sample(if(probeContaminated)null else samples.first);val mt=mm.sample(if(probeContaminated)null else samples.second)
                val paired=evidence.sample(if(both&&!probeContaminated)samples.first else null,if(both&&!probeContaminated)samples.second else null)
                if(paired!=null){
                    observedIntervals++;if(paired.bothObserved)pairedIntervals++;trafficWindow.record(paired)
                    if(both&&w!=null&&m!=null&&audit.result==RoutingAuditResult.CELLULAR&&failedChecks==0&&
                        ShieldState.wifiHealth.value?.reachable==true&&ShieldState.mobileHealth.value?.reachable==true){
                        NativeCore.observePlanningWorker(w.network.networkHandle,m.network.networkHandle,SystemClock.elapsedRealtime(),
                            paired.elapsedMs,paired.wifi.rx,paired.wifi.tx,paired.mobile.rx,paired.mobile.tx)
                    }
                }
                allocation.observe(w,m,paired,both&&audit.result==RoutingAuditResult.CELLULAR&&failedChecks==0&&failedAudits==0&&
                    ShieldState.wifiHealth.value?.reachable==true&&ShieldState.mobileHealth.value?.reachable==true)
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
                    allocation.reportObservation()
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
    /** Bounded allocation suspend phase; route journal remains SystemRouting-owned. */
    private inner class AllocationCycle(initialWifi:Network,initialMobile:Network){
        private val meter=LiveDemandMeter()
        private var anchor=System.currentTimeMillis()-15*60_000L
        private var nextAllocation=SystemClock.elapsedRealtime()+60_000
        private var nextMove=0L
        private var lastWall=System.currentTimeMillis()
        private var lastElapsed=SystemClock.elapsedRealtime()
        private var networks=initialWifi to initialMobile
        private var latest:LiveDemand?=null
        private var observation=TrafficAuditWindow()
        private var invalidObservation=false
        private val calibrationTraffic=CalibrationTrafficGuard()
        private var invalidated=false
        private fun discard(now:Long){
            calibrationTraffic.reset()
            if(!invalidated){
                meter.reset();invalidated=true
                latest=null;observation=TrafficAuditWindow();invalidObservation=false
            }
            nextAllocation=now+60_000
        }
        suspend fun evaluate(w:Link?,m:Link?,now:Long,interactive:Boolean,both:Boolean,healthy:Boolean,
                             audited:Boolean,excluded:Set<String>):Pair<Set<Int>,RoutingAuditEvidence>?{
            if(!both||!healthy||!audited||w==null||m==null){discard(now);return null}
            if(networks!=(w.network to m.network)){discard(now);networks=w.network to m.network;anchor=System.currentTimeMillis()-15*60_000L;return null}
            invalidated=false
            if(!interactive||now<nextAllocation||ShieldState.wifiHealth.value?.reachable!=true||ShieldState.mobileHealth.value?.reachable!=true)return null
            nextAllocation=now+120_000
            val wall=System.currentTimeMillis()
            if(wall<lastWall||wall-anchor>60*60_000L||now-lastElapsed>180_000L){
                anchor=wall-15*60_000L;meter.reset();latest=null;observation=TrafficAuditWindow();invalidObservation=false}
            lastWall=wall;lastElapsed=now
            if(!UsageDemand.allowed(this@NativeRoutingService)){meter.reset();latest=null;ShieldState.allocationStatus.value="Usage Access needed for safe allocation";return null}
            val snapshot=withContext(Dispatchers.IO){val apps=AppCatalog.candidates(this@NativeRoutingService,excluded)
                apps to UsageDemand.snapshot(this@NativeRoutingService,apps.keys,anchor,wall)}
            val at=SystemClock.elapsedRealtime()
            if(valid(wifi)?.network!=w.network||valid(mobile)?.network!=m.network||!defaultWifi()){discard(at);return null}
            val demand=withContext(Dispatchers.IO){meter.sample(snapshot.second,snapshot.first,at)}
            latest=demand;observation=TrafficAuditWindow();invalidObservation=false
            ShieldState.allocationStatus.value=if(demand==null)meter.status else if(at<nextMove)"Allocation cooldown" else meter.status
            if(demand==null||at<nextMove)return null
            // The Rust adaptive allocator requires both directional capacities.
            // Probe only when demand is available and passive evidence is insufficient.
            val foreground=withContext(Dispatchers.IO){UsageDemand.recentlyForeground(this@NativeRoutingService,snapshot.first,System.currentTimeMillis())}
            if(foreground==null){ShieldState.allocationStatus.value="Waiting for foreground evidence";return null}
            val fixed=ShieldState.routePlan.value?.apps?.filter{it.preference==RoutePreference.EXISTING_MOBILE}?.map{it.pkg}?.toSet().orEmpty()
            val locked=foreground+demand.busy+snapshot.first.filterValues{it in fixed}.keys
            if(!AutoCalibrationBudget.hasCandidate(demand.predicted.totals(),locked)){
                ShieldState.allocationStatus.value="Waiting for eligible idle application demand"
                return null
            }
            val capacity=AdaptiveLivePolicy.evidence(w.network,m.network,demand.epoch,at)
            val missing=capacity==null||capacity[7]!=1L||capacity[16]!=1L
            val trafficBusy=calibrationTraffic.busy(at)
            if(missing&&trafficBusy){
                val reason="Automatic calibration deferred: existing traffic is busy"
                if(ParallelLinkProbe.automaticStatus.value!=reason){
                    ParallelLinkProbe.automaticStatus.value=reason
                    ShieldState.log(reason)
                }
            }
            if(missing&&!trafficBusy&&AutoCalibrationBudget.needsCalibration(at,nextMove,interactive,healthy,audited)&&
                withContext(Dispatchers.IO){routing.journalMatches()}){
                val result=ParallelLinkProbe.run(this@NativeRoutingService,automatic=true,expectedWifi=w.network,expectedMobile=m.network,
                    sessionAllowed={
                        ShieldRun.enabled.value&&PrivilegeAudit.authorized()&&routing.permitted&&
                        valid(wifi)?.network==w.network&&valid(mobile)?.network==m.network&&
                        ShieldState.wifiHealth.value?.reachable==true&&ShieldState.mobileHealth.value?.reachable==true
                    })
                if(result!=null)ShieldState.log("Auto calibration finished; rechecking allocation with fresh directional evidence")
            }
            // Re-read foreground evidence after a possible test; no stale
            // candidate may be moved merely because it was idle before probing.
            val latestForeground=withContext(Dispatchers.IO){UsageDemand.recentlyForeground(this@NativeRoutingService,snapshot.first,System.currentTimeMillis())}
            if(latestForeground==null){ShieldState.allocationStatus.value="Waiting for foreground evidence";return null}
            if(valid(wifi)?.network!=w.network||valid(mobile)?.network!=m.network||!defaultWifi()){discard(SystemClock.elapsedRealtime());return null}
            val outcome=withContext(NonCancellable+Dispatchers.IO){if(ShieldRun.enabled.value)routing.rebalance(excluded,w.network,m.network,demand,foreground+latestForeground,snapshot.first,nextMove) else LiveResult.UNCHANGED}
            if(outcome==LiveResult.UNSAFE)error("Live allocation policy verification failed; restoring original routing")
            if(outcome!=LiveResult.APPLIED){ShieldState.log("Live allocation: "+ShieldState.allocationStatus.value);return null}
            ShieldState.allocationStatus.value="Allocation updated";nextMove=SystemClock.elapsedRealtime()+300_000
            meter.reset();latest=null;observation=TrafficAuditWindow();invalidObservation=false
            val expected=routing.expectedPolicy()
            delay(1000);var updated=RoutingAudit.inspect(this@NativeRoutingService,expected,m.network.toString().toIntOrNull()?:-1)
            if(updated.result.unhealthy){delay(1000);updated=RoutingAudit.inspect(this@NativeRoutingService,expected,m.network.toString().toIntOrNull()?:-1)}
            ShieldState.frameworkAudit.value=updated.result;ShieldState.log("System route audit: "+updated.result.label+" "+updated.detail())
            if(updated.result!=RoutingAuditResult.CELLULAR)error("Live allocation could not be verified; restoring original routing")
            return expected to updated
        }
        fun invalidateObservation(){observation=TrafficAuditWindow();invalidObservation=true;calibrationTraffic.reset()}
        fun observe(w:Link?,m:Link?,paired:PairedTraffic?,verified:Boolean){
            val valid=verified&&w!=null&&m!=null&&networks==(w.network to m.network)&&paired!=null
            calibrationTraffic.observe(SystemClock.elapsedRealtime(),if(valid)paired else null)
            if(latest==null)return
            if(!valid){invalidObservation=true;return}
            observation.record(paired)
        }
        suspend fun reportObservation(){
            val totals=observation.take();val demand=latest?:return
            val verified=!invalidObservation&&totals.durationMs in 15_000..40_000
            invalidObservation=false
            val now=SystemClock.elapsedRealtime()
            val result=withContext(Dispatchers.IO){try{NativeCore.observeDemandBalance(demand.epoch,now,routing.expectedPolicy().toIntArray(),
                longArrayOf(totals.wifiRx,totals.wifiTx,totals.mobileRx,totals.mobileTx),verified)}catch(_:LinkageError){0}}
            if(result==2)ShieldState.log("Observed link traffic differs from directional forecast across three verified windows; no forced split or capacity penalty")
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
        admissionToken?.let{ShieldRun.admission.finish(it)};admissionToken=null
        ShieldRun.stopped(this,::routing.isInitialized&& !routing.pending,stopReason)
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
