package dev.n2k02.nshield

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService

internal object BondingLaunch {
    const val INTERNET_ALPN="nshield-ipv4/1"
    fun existingVpn(context:Context):Boolean{
        val cm=context.getSystemService(ConnectivityManager::class.java)
        return cm.allNetworks.any{cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true}
    }
    fun start(context:Context,config:BondingConfig,internet:Boolean):Boolean{
        if(ShieldState.status.value!="Stopped"||SystemRouting(context).pending||existingVpn(context)||
            VpnService.prepare(context)!=null||BondingPreferences.load(context)!=config||
            (internet&&android.os.Build.VERSION.SDK_INT<29))return false
        ShieldState.bondingLabActive.value=true
        ShieldState.status.value="Starting bonding lab"
        return try{
            context.startForegroundService(Intent(context,BondingLabService::class.java).setAction("start")
                .putExtra("host",config.host).putExtra("alias",config.alias).putExtra("internet",internet))
            true
        }catch(_:Exception){
            ShieldState.bondingLabActive.value=false;ShieldState.status.value="Stopped"
            ShieldState.notice.value="Could not start bonding."
            false
        }
    }
}
internal object AcceleratorMode {
    enum class Choice{BLOCKED,BONDING,SYSTEM,RELAY}
    fun choose(idle:Boolean,existingVpn:Boolean,paired:Boolean,approved:Boolean,platformSupported:Boolean,shizukuReady:Boolean):Choice=when{
        !idle||existingVpn->Choice.BLOCKED
        paired&&approved&&platformSupported->Choice.BONDING
        shizukuReady->Choice.SYSTEM
        else->Choice.RELAY
    }
}
