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
    private val retry=Runnable{launchWorker()}
    @Volatile private var stopping=false
    private val poll=object:Runnable{
        override fun run(){
            if(stopping||token==0L)return
            val value=NativeCore.embeddedRelayStatus(token)
            when(value){
                1->{ShieldState.embeddedRelayStatus.value="Ready for paired client";ShieldState.embeddedRelayProfile.value=profile}
                2->{ShieldState.embeddedRelayStatus.value="Paired client connected";ShieldState.embeddedRelayProfile.value=profile}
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
        val dir=File(parent,host)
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
                ShieldState.embeddedRelayProfile.value=null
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
