package dev.n2k02.nshield

import android.app.*
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.io.File
import java.net.Inet4Address

/** One user-started Rust server. No VPN, root, or Shizuku needed on the relay
 * phone. The service keeps ownership until the native worker has exited. */
class EmbeddedRelayService:Service(){
    private val handler=Handler(Looper.getMainLooper())
    private var token=0L
    private var worker:Thread?=null
    private var profile:File?=null
    private var companion=false
    private var started=false
    private var boundHost:String?=null
    private var discovery:java.io.Closeable?=null
    private var restart=false
    private var nextAdvertise=0L
    private val retry=Runnable{launchWorker()}
    @Volatile private var stopping=false
    private val poll=object:Runnable{
        override fun run(){
            if(stopping||token==0L)return
            if(address()!=boundHost){
                restart=true;discovery?.close();discovery=null
                ShieldState.embeddedRelayProfile.value=null
                ShieldState.embeddedRelayStatus.value="Updating relay address"
                NativeCore.stopEmbeddedRelay(token)
                return
            }
            val value=NativeCore.embeddedRelayStatus(token)
            val now=android.os.SystemClock.elapsedRealtime()
            if(value in 1..2&&discovery==null&&now>=nextAdvertise){
                nextAdvertise=now+5000
                val host=boundHost
                val original=profile
                if(host!=null&&original!=null){
                    runCatching{
                        val data=org.json.JSONObject(original.readText())
                        val ca=android.util.Base64.decode(data.getString("ca"),android.util.Base64.NO_WRAP)
                        data.put("address",host)
                        val exported=File(cacheDir,"nshield-pairing-current.json")
                        val atomic=android.util.AtomicFile(exported)
                        val stream=atomic.startWrite()
                        try{stream.write(data.toString().toByteArray(Charsets.UTF_8));atomic.finishWrite(stream)}catch(e:Exception){atomic.failWrite(stream);throw e}
                        ShieldState.embeddedRelayProfile.value=exported
                        discovery=RelayDiscovery.advertise(this@EmbeddedRelayService,ca,host)
                    }
                }
            }
            when(value){
                1->{ShieldState.embeddedRelayStatus.value="Ready for paired client"}
                2->{ShieldState.embeddedRelayStatus.value="Paired client connected"}
            }
            if(value>=0)handler.postDelayed(this,500)
        }
    }
    override fun onBind(intent:Intent?):IBinder?=null
    private fun address():String?{
        val cm=getSystemService(ConnectivityManager::class.java)
        val candidates=cm.allNetworks.mapNotNull{n->
            val caps=cm.getNetworkCapabilities(n)?:return@mapNotNull null
            if(!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))return@mapNotNull null
            val priority=when{
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)->0
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)->1
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)->2
                else->return@mapNotNull null
            }
            val ip=cm.getLinkProperties(n)?.linkAddresses?.map{it.address}?.filterIsInstance<Inet4Address>()
                ?.firstOrNull{BondingConfig.usableAddress(it)}?.hostAddress?:return@mapNotNull null
            priority to ip
        }
        return candidates.minWithOrNull(compareBy<Pair<Int,String>>{it.first}.thenBy{it.second})?.second
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        if(intent?.action=="stop"){
            if(companion)stopService(Intent(this,NativeRoutingService::class.java))
            requestStop();return START_NOT_STICKY
        }
        if(started)return START_NOT_STICKY
        started=true
        companion=intent?.getBooleanExtra("companion",false)==true
        val manager=getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("embedded_relay","Private relay",NotificationManager.IMPORTANCE_LOW))
        val stop=PendingIntent.getService(this,20,Intent(this,EmbeddedRelayService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        startForeground(20,Notification.Builder(this,"embedded_relay").setSmallIcon(R.drawable.ic_accelerator_notification)
            .setContentTitle("NShield private relay").setContentText("Authenticated Rust relay")
            .setOngoing(true).addAction(Notification.Action.Builder(null,"Stop",stop).build()).build())
        val allowed=if(companion)ShieldState.nativeActive.value else
            ShieldState.status.value=="Starting relay server"&&!ShieldState.nativeActive.value&&!SystemRouting(this).pending
        if(intent?.action!="start"||!NativeCore.available||!ShieldState.embeddedRelayActive.value||!allowed||ShieldState.bondingLabActive.value){
            fail("Relay cannot start while another mode is active.");return START_NOT_STICKY
        }
        launchWorker()
        return START_NOT_STICKY
    }
    private fun launchWorker(){
        if(stopping||worker!=null)return
        if(companion&&!ShieldState.nativeActive.value){requestStop();return}
        val host=address()
        if(host==null){
            ShieldState.embeddedRelayStatus.value="Waiting for network"
            if(!companion)ShieldState.status.value="Waiting for relay network"
            handler.postDelayed(retry,2000)
            return
        }
        val parent=File(filesDir,"relay-identities")
        if(!parent.isDirectory&&!parent.mkdirs()){fail("Relay identity storage unavailable.");return}
        val dir=File(parent,"stable")
        // Preserve a previously issued identity where unambiguous. Its old
        // certificate hostname remains the TLS name, not a routing address.
        if(!dir.exists()){
            val legacy=File(parent,host).takeIf{File(it,"android.nshield-pairing.json").isFile}
                ?:parent.listFiles()?.filter{it.isDirectory&&File(it,"android.nshield-pairing.json").isFile}?.singleOrNull()
            if(legacy!=null&&!legacy.renameTo(dir)){fail("Relay identity migration failed.");return}
        }
        boundHost=host;restart=false;nextAdvertise=0L
        profile=File(dir,"android.nshield-pairing.json")
        token=NativeCore.reserveEmbeddedRelay()
        if(token==0L){fail("Relay worker already reserved.");return}
        val id=token
        ShieldState.embeddedRelayStatus.value="Generating credentials and starting server"
        worker=Thread({
            val result=try{NativeCore.runEmbeddedRelay(id,dir.absolutePath,host)}catch(_:Exception){-1}
            handler.post{
                handler.removeCallbacks(poll)
                token=0;worker=null
                discovery?.close();discovery=null
                ShieldState.embeddedRelayProfile.value=null
                File(cacheDir,"nshield-pairing-current.json").delete()
                if(restart&&!stopping){handler.post(retry);return@post}
                ShieldState.embeddedRelayActive.value=false
                ShieldState.embeddedRelayStatus.value="Stopped"
                if(!companion)ShieldState.status.value="Stopped"
                if(result!=0&&!stopping)ShieldState.notice.value="Relay failed to start or disconnected."
                ShieldState.log("Embedded Rust relay stopped")
                stopSelf()
            }
        },"nshield-relay").apply{start()}
        if(!companion)ShieldState.status.value="Relay server active"
        handler.post(poll)
    }
    private fun fail(message:String){
        ShieldState.notice.value=message
        ShieldState.embeddedRelayActive.value=false
        ShieldState.embeddedRelayStatus.value="Stopped"
        if(!companion)ShieldState.status.value="Stopped"
        stopSelf()
    }
    private fun requestStop(){
        stopping=true;handler.removeCallbacks(poll);handler.removeCallbacks(retry)
        discovery?.close();discovery=null
        File(cacheDir,"nshield-pairing-current.json").delete()
        ShieldState.embeddedRelayProfile.value=null
        ShieldState.embeddedRelayStatus.value="Stopping"
        if(token!=0L)NativeCore.stopEmbeddedRelay(token)
        if(worker==null){
            ShieldState.embeddedRelayActive.value=false
            ShieldState.embeddedRelayStatus.value="Stopped"
            if(!companion)ShieldState.status.value="Stopped"
            stopSelf()
        }
    }
    override fun onDestroy(){requestStop();super.onDestroy()}
}
