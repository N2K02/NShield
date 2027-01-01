package dev.n2k02.nshield

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.VpnService
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import com.mqvpn.sdk.core.MqvpnVpnService
import com.mqvpn.sdk.core.model.MqvpnConfig
import com.mqvpn.sdk.core.model.MqvpnState
import com.mqvpn.sdk.core.model.TunnelInfo

/** Uses the SDK's protected network-bound UDP sockets and hybrid TCP lane.
 * The SDK owns the TUN file descriptor; never create an unauthenticated tunnel. */
class BondingVpnService:MqvpnVpnService(){
    @Volatile private var allowed:Map<Int,String> = emptyMap()
    private var started=false
    private val handler=Handler(Looper.getMainLooper())
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        if(started)return START_NOT_STICKY
        val request=BondingFeature.takeRequest()
        if(request==null||!BondingFeature.canStart(this)||VpnService.prepare(this)!=null||!BondingGate.validAllowlist(request.allowed)){
            stopSelf();return START_NOT_STICKY
        }
        return try{
            allowed=request.allowed
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel("bonding_lab","Bonded relay",NotificationManager.IMPORTANCE_LOW))
            startForeground(14,Notification.Builder(this,"bonding_lab").setSmallIcon(R.drawable.ic_accelerator_notification)
                .setContentTitle("NShield bonding lab").setContentText("User-controlled multipath relay").setOngoing(true).build())
            started=true
            // Deliberately do not call resolveConfig(): it persists credentials for sticky restart.
            startTunnel(request.config)
            START_NOT_STICKY
        }catch(_:Exception){BondingFeature.failure.value="Bonding service could not start.";stopSelf();START_NOT_STICKY}
    }

    override fun onCreateTun(info:TunnelInfo,config:MqvpnConfig):ParcelFileDescriptor{
        check(BondingFeature.running.value&&!ShieldState.nativeActive.value&&!SystemRouting(this).pending)
        check(!config.insecure&&config.multipathEnabled&&config.hybridEnabled&&BondingGate.validAllowlist(allowed))
        val builder=Builder().setSession("NShield bonding lab").addAddress(info.assignedIp,info.prefix)
            .setMtu(info.mtu).addRoute("0.0.0.0",0)
        val ip6=info.assignedIp6
        if(info.hasV6&&ip6!=null)builder.addAddress(ip6,info.prefix6).addRoute("::",0)
        // With no IPv6 address, route or IPv6 DNS, Android blocks IPv6 for
        // included apps rather than silently letting it escape the tunnel.
        config.dnsServers.forEach{builder.addDnsServer(it)}
        val routing=SystemRouting(this)
        for((uid,pkg) in allowed){
            check(routing.selectionUids(setOf(pkg))==setOf(uid))
            builder.addAllowedApplication(pkg)
        }
        return builder.establish()?:error("VPN permission or tunnel unavailable")
    }

    override fun onVpnStateChanged(newState:MqvpnState){
        when(newState){
            is MqvpnState.Connected->ShieldState.log("Bonding relay: connected")
            is MqvpnState.Error->{BondingFeature.failure.value="Bonded relay connection failed. Verify the relay and connection link.";handler.post{stopSelf()}}
            is MqvpnState.Disconnected->handler.post{stopSelf()}
            else->{}
        }
    }
    override fun onDestroy(){
        try{super.onDestroy()}finally{
            allowed=emptyMap();started=false
            stopForeground(STOP_FOREGROUND_REMOVE)
            BondingFeature.markStopped()
        }
    }
}
