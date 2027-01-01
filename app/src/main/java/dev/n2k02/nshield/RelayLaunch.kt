package dev.n2k02.nshield

import android.content.Context
import android.content.Intent

/** Relay startup shares the Home session lifecycle. A paired client never
 * starts an unnecessary listener; an unpaired native session owns its relay. */
internal object RelayLaunch {
    fun canStart(companion:Boolean,nativeActive:Boolean,bondingActive:Boolean,pending:Boolean,status:String,relayActive:Boolean):Boolean=
        !relayActive&&!bondingActive&&if(companion)nativeActive else !nativeActive&&!pending&&status=="Stopped"

    fun start(context:Context,companion:Boolean=false):Boolean{
        if(!NativeCore.available||!canStart(companion,ShieldState.nativeActive.value,ShieldState.bondingLabActive.value,
                SystemRouting(context).pending,ShieldState.status.value,ShieldState.embeddedRelayActive.value))return false
        ShieldState.embeddedRelayActive.value=true
        ShieldState.embeddedRelayStatus.value="Starting"
        if(!companion)ShieldState.status.value="Starting relay server"
        return try{
            context.startForegroundService(Intent(context,EmbeddedRelayService::class.java)
                .setAction("start").putExtra("companion",companion))
            true
        }catch(_:Exception){
            ShieldState.embeddedRelayActive.value=false
            ShieldState.embeddedRelayStatus.value="Stopped"
            if(!companion)ShieldState.status.value="Stopped"
            ShieldState.notice.value="Could not start relay."
            false
        }
    }
}
