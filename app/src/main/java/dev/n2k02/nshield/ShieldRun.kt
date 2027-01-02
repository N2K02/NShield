package dev.n2k02.nshield
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.app.AppOpsManager
import android.media.AudioManager
import android.os.PowerManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow

/** User intent survives reboot/process death and own APK replacement.
 * Runtime service/journal truth is independent. No auto authorization or launch bypass.
 */
internal object ShieldRun{
    private const val KEY="desired_enabled"
    const val EXTRA_TOKEN="dev.n2k02.nshield.START_TOKEN"
    val enabled=MutableStateFlow(false)
    val pending=MutableStateFlow("")
    val admission=RunAdmission()
    private var initialized=false
    private var lastAttempt=0L
    @Synchronized fun init(c:Context){if(!initialized){enabled.value=c.getSharedPreferences("shield",Context.MODE_PRIVATE).getBoolean(KEY,false);initialized=true}}
    @Synchronized fun set(c:Context,value:Boolean):Boolean{
        init(c)
        if(!c.getSharedPreferences("shield",Context.MODE_PRIVATE).edit().putBoolean(KEY,value).commit()){
            if(!value){enabled.value=false;admission.cancelPending()}
            ShieldState.notice.value="Could not persist accelerator preference. Verify it before restarting.";return false
        }
        enabled.value=value;lastAttempt=0L
        if(!value){admission.cancelPending();pending.value=""}
        else pending.value="Waiting to start"
        return true
    }
    @Synchronized fun request(c:Context,foreground:Boolean=false,policyChanged:Boolean=false){
        init(c)
        if(!enabled.value||admission.runningOrQueued()||ShieldState.nativeActive.value)return
        if(admission.installing()){pending.value="Waiting for verified update installation";return}
        val now=android.os.SystemClock.elapsedRealtime()
        if(!foreground&&!policyChanged&&lastAttempt!=0L&&now-lastAttempt<15_000)return
        lastAttempt=now
        val mode=CellularAvailability.refresh(c)
        val existing=SystemRouting(c)
        val single=ShieldState.singleLink.value
        val startPath=cellularStartPath(mode,existing.pending,single)
        if(startPath==CellularStartPath.PASSIVE){
            // No cell request, service, traffic or Shizuku requirement for passive
            // Wi-Fi only/temporarily unavailable mode. ON remains durable.
            pending.value=when(single){SingleLink.WIFI->"Wi-Fi only • normal routing";SingleLink.MOBILE->"Mobile data only • normal routing";else->mode.explanation}
            return
        }
        if(Build.VERSION.SDK_INT<33){pending.value="System routing unavailable";return}
        if(!PrivilegeAudit.authorized()||!existing.permitted){pending.value="Waiting for Shizuku authorization";return}
        if(!AdaptiveLivePolicy.communicationClear(c)){pending.value="Waiting for active communication to end";return}
        val cm=c.getSystemService(ConnectivityManager::class.java)
        val defaultNetwork=cm?.activeNetwork
        val caps=defaultNetwork?.let{cm.getNetworkCapabilities(it)}
        if(startPath==CellularStartPath.DUAL&&(caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)!=true||
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)||
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))){
            pending.value="Waiting for validated Wi-Fi without VPN";return
        }
        // Existing journals must remain recoverable even when new writes are blocked.
        if(startPath==CellularStartPath.DUAL&&!existing.pending){
            val blocker=AdaptiveLivePolicy.startupBlocker(c,defaultNetwork)
            if(blocker!=RoutingBlocker.NONE){
                if(pending.value!=blocker.detail)ShieldState.log("Routing preflight: "+blocker.name)
                pending.value=blocker.detail;return
            }
        }
        val token=admission.reserve(enabled.value)?:return
        ShieldState.status.value="Starting native routing";pending.value=""
        try{c.startForegroundService(Intent(c,NativeRoutingService::class.java).setAction("automatic").putExtra(EXTRA_TOKEN,token))}
        catch(_:RuntimeException){
            admission.reject(token);ShieldState.status.value="Stopped"
            pending.value="Waiting for Android to permit a background start; open NShield"
        }
    }
    fun stopped(c:Context,restored:Boolean,reason:String?=null){
        init(c)
        pending.value=when{
            !restored->"Restore required before another start"
            enabled.value&&ShieldState.singleLink.value==SingleLink.MOBILE->"Mobile data only • normal routing"
            enabled.value&&ShieldState.singleLink.value==SingleLink.WIFI->"Wi-Fi only • normal routing"
            enabled.value->reason?.takeIf{it.isNotBlank()}?:"Waiting to resume safely"
            else->""
        }
    }
}
class ResumeShieldReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){
        if(intent.action==Intent.ACTION_BOOT_COMPLETED||intent.action==Intent.ACTION_MY_PACKAGE_REPLACED){
            // Android decides whether this background foreground-service start is allowed.
            // If denied, durable ON remains pending for the next permitted foreground launch.
            ShieldRun.init(context);ShieldRun.request(context)
        }
    }
}


class NShieldApplication:android.app.Application(){
    override fun onCreate(){
        super.onCreate();ShieldRun.init(this);CellularAvailability.refresh(this);LiveUpdater.init(this)
        val handler=android.os.Handler(android.os.Looper.getMainLooper())
        // Coalesce policy callbacks; no periodic background polling or automatic grants.
        val retry=Runnable{if(ShieldRun.enabled.value)ShieldRun.request(this,policyChanged=true)}
        fun policySignal(){handler.removeCallbacks(retry);if(ShieldRun.enabled.value)handler.postDelayed(retry,500)}
        val receiver=object:BroadcastReceiver(){
            override fun onReceive(context:Context,intent:Intent){policySignal()}
        }
        val filter=IntentFilter().apply{
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(ConnectivityManager.ACTION_RESTRICT_BACKGROUND_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        runCatching{
            if(Build.VERSION.SDK_INT>=33)registerReceiver(receiver,filter,Context.RECEIVER_NOT_EXPORTED)
            else{
                @Suppress("DEPRECATION")
                registerReceiver(receiver,filter)
            }
        }
        if(Build.VERSION.SDK_INT>=29)runCatching{
            getSystemService(PowerManager::class.java).addThermalStatusListener(mainExecutor){policySignal()}
        }
        if(Build.VERSION.SDK_INT>=31)runCatching{
            getSystemService(AudioManager::class.java).addOnModeChangedListener(mainExecutor){policySignal()}
        }
        runCatching{
            getSystemService(AppOpsManager::class.java).startWatchingMode(
                AppOpsManager.OPSTR_GET_USAGE_STATS,packageName,
                AppOpsManager.OnOpChangedListener{_,pkg->if(pkg==packageName)handler.post{policySignal()}})
        }
        // Reuse existing authorization signal; no permission request here.
        runCatching{rikka.shizuku.Shizuku.addBinderReceivedListenerSticky(rikka.shizuku.Shizuku.OnBinderReceivedListener{
            handler.post{policySignal()}
        })}
        runCatching{getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(
            object:ConnectivityManager.NetworkCallback(){
                override fun onAvailable(network:android.net.Network){if(ShieldRun.enabled.value)handler.post{ShieldRun.request(this@NShieldApplication)}}
                override fun onCapabilitiesChanged(network:android.net.Network,caps:NetworkCapabilities){
                    if(ShieldRun.enabled.value)handler.post{ShieldRun.request(this@NShieldApplication)}
                }
                override fun onLost(network:android.net.Network){if(ShieldRun.enabled.value)handler.post{ShieldRun.request(this@NShieldApplication)}}
            },handler)}
    }
}
