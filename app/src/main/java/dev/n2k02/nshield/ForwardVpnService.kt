package dev.n2k02.nshield

import android.app.*
import android.content.Intent
import android.net.*
import android.os.*
import android.content.pm.PackageManager
import java.util.concurrent.atomic.AtomicLong

/** Explicit experimental mode. Owns two network leases and a local Rust TUN.
 * No system preference changes and no artificial mobile byte budget. */
class ForwardVpnService:VpnService(){
    companion object{private val sequence=AtomicLong(0)}
    private val handler=Handler(Looper.getMainLooper())
    private val cm get()=getSystemService(ConnectivityManager::class.java)
    private data class Link(val network:Network,val caps:NetworkCapabilities?,val blocked:Boolean)
    private var wifi:Link?=null
    private var mobile:Link?=null
    private var wifiCallback:ConnectivityManager.NetworkCallback?=null
    private var mobileCallback:ConnectivityManager.NetworkCallback?=null
    private var fd:ParcelFileDescriptor?=null
    private var session=0L
    private var running=false
    private var worker:Thread?=null
    private var noLinksAt=0L
    private var lastHandles=emptyList<Network>()
    private var health:HealthWindow?=null
    private var probeRunning=false
    private var nextProbe=0L
    private val ticker=object:Runnable{
        override fun run(){
            if(!running)return
            refresh()
            if(running)handler.postDelayed(this,1000)
        }
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        if(intent?.action!="start"){stopSelf();return START_NOT_STICKY}
        if(running)return START_NOT_STICKY
        try{
            check(Build.VERSION.SDK_INT>=29){"Android 10+ required"}
            check(NativeCore.available&&!SystemRouting(this).pending)
            val manager=getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel("accelerator","Internet accelerator",NotificationManager.IMPORTANCE_LOW))
            val stop=PendingIntent.getService(this,7,Intent(this,ForwardVpnService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            startForeground(2,Notification.Builder(this,"accelerator").setSmallIcon(R.drawable.ic_shield).setContentTitle("NShield accelerator").setContentText("Experimental Wi-Fi + mobile forwarding").addAction(Notification.Action.Builder(null,"Stop",stop).build()).setOngoing(true).build())
            running=true;session=sequence.incrementAndGet()
            ShieldState.forwardActive.value=true
            ShieldState.wifiReady.value=false;ShieldState.mobileReady.value=false
            check(NativeCore.forwardPrepare(session))
            ShieldState.status.value="Waiting for internet links"
            ShieldState.forwardWifiBytes.value=0;ShieldState.forwardMobileBytes.value=0;ShieldState.forwardFlows.value=0
            ShieldState.forwarding.value=ForwardMetrics()
            wifiCallback=request(NetworkCapabilities.TRANSPORT_WIFI)
            mobileCallback=request(NetworkCapabilities.TRANSPORT_CELLULAR)
            noLinksAt=SystemClock.elapsedRealtime()
            handler.post(ticker)
        }catch(e:Exception){ShieldState.log("Accelerator start failed: "+e.javaClass.simpleName);stopSelf()}
        return START_NOT_STICKY
    }
    private fun request(transport:Int):ConnectivityManager.NetworkCallback?{
        val isWifi=transport==NetworkCapabilities.TRANSPORT_WIFI
        fun get()=if(isWifi)wifi else mobile
        fun set(l:Link?){if(isWifi)wifi=l else mobile=l}
        val callback=object:ConnectivityManager.NetworkCallback(){
            override fun onAvailable(n:Network){if(running){set(Link(n,null,true));refresh()}}
            override fun onCapabilitiesChanged(n:Network,c:NetworkCapabilities){if(running&&get()?.network==n){set(get()?.copy(caps=c));refresh()}}
            override fun onBlockedStatusChanged(n:Network,blocked:Boolean){if(running&&get()?.network==n){set(get()?.copy(blocked=blocked));refresh()}}
            override fun onLost(n:Network){if(running&&get()?.network==n){set(null);refresh()}}
        }
        return try{
            val r=NetworkRequest.Builder().addTransportType(transport).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
            cm.requestNetwork(r,callback,handler);callback
        }catch(e:Exception){ShieldState.log((if(isWifi)"Wi-Fi" else "Cellular")+" request unavailable: "+e.javaClass.simpleName);null}
    }
    private fun valid(l:Link?):Link?=l?.takeIf{!it.blocked&&it.caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)==true&&it.caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)}
    private fun refresh(){
        if(!running)return
        val w=valid(wifi);val m=valid(mobile)
        val wasWifi=ShieldState.wifiReady.value;val wasMobile=ShieldState.mobileReady.value
        ShieldState.wifiReady.value=w!=null;ShieldState.mobileReady.value=m!=null
        if(wasWifi!=(w!=null)||wasMobile!=(m!=null))ShieldState.log("Accelerator links: Wi-Fi="+(w!=null)+" mobile="+(m!=null))
        NativeCore.forwardUpdate(session,w?.network?.networkHandle?:0,m?.network?.networkHandle?:0,w?.caps?.linkDownstreamBandwidthKbps?:0,m?.caps?.linkDownstreamBandwidthKbps?:0)
        val available=listOfNotNull(w?.network,m?.network)
        if(available.isEmpty()){
            val now=SystemClock.elapsedRealtime()
            if(noLinksAt==0L)noLinksAt=now
            if(now-noLinksAt>15_000){ShieldState.log("No validated link; releasing accelerator");stopSelf()}
            return
        }
        noLinksAt=0
        if(fd==null){
            try{establish(available)}catch(e:Exception){ShieldState.log("Accelerator VPN failed: "+e.javaClass.simpleName);stopSelf();return}
        }else if(lastHandles!=available){
            if(!setUnderlyingNetworks(available.toTypedArray())){ShieldState.log("Underlying network update failed");stopSelf();return};lastHandles=available
        }
        ShieldState.status.value=if(w!=null&&m!=null)"Accelerator • Wi-Fi + mobile" else if(w!=null)"Accelerator • Wi-Fi only" else "Accelerator • Mobile only"
        ShieldState.links.value=if(w!=null&&m!=null)"Both links validated" else "Waiting for second validated link"
        if(fd!=null){
            val now=SystemClock.elapsedRealtime()
            val check=health?:HealthWindow(now).also{health=it}
            if(check.expired(now)){
                ShieldState.notice.value="VPN internet check failed. Returning to normal routing."
                ShieldState.log("VPN internet check failed; stopping accelerator")
                stopSelf();return
            }
            if(!check.verified)ShieldState.status.value="Verifying VPN internet"
            if(!probeRunning&&now>=nextProbe)probeVpn(check,now)
        }
        NativeCore.forwardStats(session)?.takeIf{it.size==13}?.let{
            ForwardMetrics.read(it)?.let{m->ShieldState.forwarding.value=m}
            ShieldState.forwardWifiBytes.value=it[0];ShieldState.forwardMobileBytes.value=it[1];ShieldState.forwardFlows.value=it[2]
        }
    }
    private fun probeVpn(check:HealthWindow,now:Long){
        val n=cm.activeNetwork?:return
        if(cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)!=true)return
        probeRunning=true
        val id=session
        Thread({
            val ok=InternetHealth.probe(n)
            handler.post{
                if(!running||id!=session||health!==check)return@post
                probeRunning=false
                if(cm.activeNetwork!=n){nextProbe=0;return@post}
                val at=SystemClock.elapsedRealtime()
                check.record(ok,at)
                ShieldState.internetHealth.value=if(ok)"VPN internet reachable" else "VPN internet check failed"
                ShieldState.log("VPN internet check: "+if(ok)"passed" else "failed")
                nextProbe=at+if(ok)25_000 else 2000
                if(check.expired(at)){
                    ShieldState.notice.value="VPN internet check failed. Returning to normal routing."
                    stopSelf()
                }
            }
        },"NShield-health").apply{isDaemon=true;start()}
        nextProbe=now+2000
    }
    private fun establish(networks:List<Network>){
        val prefs=getSharedPreferences("shield",MODE_PRIVATE)
        val excluded=AppSelection.sanitize(prefs.getStringSet("excludedApps",Exclusions.DEFAULT)?:Exclusions.DEFAULT,packageName)
        // Include NShield for end-to-end checks. Rust protects each outbound socket.
        val builder=Builder().setSession("NShield accelerator").setMtu(1500).setBlocking(false)
            .addAddress("10.112.0.2",32).addAddress("fd11:1200::2",128)
            .addRoute("0.0.0.0",0).addRoute("::",0)
            .addDnsServer("1.1.1.1").addDnsServer("2606:4700:4700::1111")
            .setUnderlyingNetworks(networks.toTypedArray())
        for(app in excluded){try{builder.addDisallowedApplication(app)}catch(e:PackageManager.NameNotFoundException){if(app==packageName)throw e}}
        val tun=builder.establish()?:error("VPN consent required")
        fd=tun;lastHandles=networks
        health=HealthWindow(SystemClock.elapsedRealtime());nextProbe=0
        ShieldState.internetHealth.value="Checking VPN internet"
        val id=session
        worker=Thread({
            val result=try{NativeCore.forwardRun(this,tun.fd,id)}catch(_:Throwable){-1}
            handler.post{if(running&&session==id){if(result!=0)ShieldState.log("Rust forwarding engine exited");stopSelf()}}
        },"NShield-forward").also{it.start()}
        ShieldState.log("Experimental dual-link TUN established")
    }
    override fun onRevoke(){stopSelf();super.onRevoke()}
    override fun onDestroy(){
        running=false;handler.removeCallbacksAndMessages(null)
        health=null;ShieldState.internetHealth.value="Not checked"
        ShieldState.status.value="Stopping accelerator"
        ShieldState.wifiReady.value=false;ShieldState.mobileReady.value=false
        ShieldState.log("VPN accelerator stop requested")
        if(session!=0L)runCatching{NativeCore.forwardStop(session)}
        try{fd?.close()}catch(_:Exception){};fd=null
        listOfNotNull(wifiCallback,mobileCallback).forEach{runCatching{cm.unregisterNetworkCallback(it)}}
        wifiCallback=null;mobileCallback=null;wifi=null;mobile=null
        val previousWorker=worker;worker=null
        stopForeground(STOP_FOREGROUND_REMOVE);super.onDestroy()
        // Rust owns a duplicate TUN descriptor. Wait off the main thread until
        // cancellation has actually released it before allowing a new session.
        if(previousWorker!=null&&previousWorker.isAlive){
            Thread({
                try{previousWorker.join(10_000)}catch(_:InterruptedException){}
                if(previousWorker.isAlive){ShieldState.log("Rust shutdown delayed");ShieldState.notice.value="VPN engine still stopping";try{previousWorker.join()}catch(_:InterruptedException){}}
                handler.post{finishStop()}
            },"NShield-stop").start()
        }else finishStop()
    }
    private fun finishStop(){
        ShieldState.forwardActive.value=false
        ShieldState.status.value="Stopped";ShieldState.links.value="Secondary network off"
        ShieldState.log("Accelerator stopped")
    }
}
