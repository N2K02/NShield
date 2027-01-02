package dev.n2k02.nshield

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.provider.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

/** No-VPN routing experiment. The framework owns packet routing, not this app.
 * Configuration is persistent, not an ephemeral lease. Never replace another
 * writer's policy or write a list we cannot parse. */
object UidPreference {
    const val KEY="mobile_data_preferred_uids"
    fun parse(raw:String?):Set<Int>? {
        if(raw.isNullOrEmpty())return emptySet()
        if(raw.length>16384)return null
        val values=raw.split(';').map{it.toIntOrNull()?.takeIf{n->n>=0}?:return null}
        return values.toSet()
    }
    fun encode(values:Set<Int>):String=values.sorted().joinToString(";")
    fun merge(original:String?,add:Set<Int>,excluded:Set<Int>):String? {
        val before=parse(original)?:return null
        if(add.any{it !in 10000..19999}||add.any{it in excluded})return null
        return encode(before+add)
    }
    fun canRestore(current:String?,applied:String):Boolean = current==applied || (current!=null&&parse(current)?.let{it==parse(applied)}==true)
    fun canRestoreTransition(current:String?,applied:String,previous:String?):Boolean=canRestore(current,applied)||(previous!=null&&canRestore(current,previous))
}

object PrivilegeAudit {
    const val WRITE="android.permission.WRITE_SECURE_SETTINGS"
    private val names=listOf(WRITE,"android.permission.NETWORK_SETTINGS",
        "android.permission.CONNECTIVITY_INTERNAL","android.permission.MANAGE_NETWORK_POLICY",
        "android.permission.NETWORK_STACK","android.permission.DUMP","android.permission.NETWORK_FACTORY",
        "android.permission.MANAGE_TEST_NETWORKS","android.permission.CREATE_APP_SPECIFIC_NETWORK")
    fun authorized():Boolean=runCatching{Shizuku.pingBinder()&&Shizuku.getUid()==2000&&Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED}.getOrDefault(false)
    internal fun snapshot(c:Context,includeGrants:Boolean=false):PrivilegeState {
        val connection=runCatching{
            when{
                !Shizuku.pingBinder()->ShellConnection.OFFLINE
                Shizuku.getUid()!=2000->ShellConnection.UNSUPPORTED
                Shizuku.checkSelfPermission()!=PackageManager.PERMISSION_GRANTED->ShellConnection.UNAUTHORIZED
                else->ShellConnection.AUTHORIZED
            }
        }.getOrDefault(ShellConnection.OFFLINE)
        // Home/setup only need the secure-settings grant; detailed diagnostics
        // explicitly request the remaining shell permission probes.
        val writeGranted=canWrite(c)
        val requested=if(includeGrants)names else if(!writeGranted)listOf(WRITE) else emptyList()
        val grants=if(connection==ShellConnection.AUTHORIZED) requested.map{p->
            val result=runCatching{Shizuku.checkRemotePermission(p)}.getOrNull()
            ShellGrant(p.substringAfterLast('.'),when(result){
                PackageManager.PERMISSION_GRANTED->true
                PackageManager.PERMISSION_DENIED->false
                else->null
            })
        }else emptyList()
        return PrivilegeState(connection,writeGranted,Build.VERSION.SDK_INT>=33&&Process.myUid() in 10000..19999,grants,UsageDemand.allowed(c))
    }
    fun request(){if(Shizuku.pingBinder()&&Shizuku.getUid()==2000&&!authorized())Shizuku.requestPermission(710)}
    fun canWrite(c:Context)=c.checkSelfPermission(WRITE)==PackageManager.PERMISSION_GRANTED
    suspend fun grant(c:Context):Boolean {
        if(!authorized()||Process.myUid() !in 10000..19999||
            runCatching{Shizuku.checkRemotePermission(WRITE)}.getOrDefault(-1)!=PackageManager.PERMISSION_GRANTED)return false
        val args=Shizuku.UserServiceArgs(ComponentName(c,NetworkGrantService::class.java))
            .processNameSuffix("network_grant").version(NetworkGrantService.PROTOCOL_VERSION).daemon(false)
        val pending=CompletableDeferred<IBinder>()
        val connection=object:ServiceConnection{
            override fun onServiceConnected(name:ComponentName,service:IBinder){pending.complete(service)}
            override fun onServiceDisconnected(name:ComponentName){pending.cancel()}
        }
        return try{
            Shizuku.bindUserService(args,connection)
            val binder=withTimeoutOrNull(8000){pending.await()}?:return false
            if(!authorized())return false
            withContext(Dispatchers.IO){
                val data=Parcel.obtain();val reply=Parcel.obtain()
                try{
                    data.writeInterfaceToken(NetworkGrantService.DESCRIPTOR)
                    if(!binder.transact(NetworkGrantService.GRANT,data,reply,0))return@withContext false
                    reply.readException()
                    reply.readInt()==1 && canWrite(c)
                }finally{data.recycle();reply.recycle()}
            }
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){false}
        finally{runCatching{Shizuku.unbindUserService(args,connection,true)}}
    }
}

class SystemRouting(private val context:Context) {
    private companion object { val policyLock=Any() }
    private val prefs=context.getSharedPreferences("system_routing",Context.MODE_PRIVATE)
    private val resolver=context.contentResolver
    val pending:Boolean get()=prefs.getBoolean("pending",false)
    val permitted:Boolean get()=Build.VERSION.SDK_INT>=33&&Process.myUid() in 10000..19999&&PrivilegeAudit.canWrite(context)
    private fun read():String?=Settings.Secure.getString(resolver,UidPreference.KEY)
    fun selectionUids(packages:Set<String>):Set<Int> {
        val pm=context.packageManager
        return packages.mapNotNull{pkg->
            val info=runCatching{pm.getApplicationInfo(pkg,0)}.getOrNull()?:return@mapNotNull null
            runCatching{AppCatalog.eligibleUid(pm,info)}.getOrNull()
        }.toSet()
    }
    /** Initial app-count distribution, weighted by Android's advertised link
     * estimates. No rate or byte limits. No auto rewrite of existing sockets. */
    fun applyAutomatic(excluded:Set<String>,managed:Boolean=false,leasedMobile:android.net.Network?=null):String = synchronized(policyLock) {
        if(!permitted||!PrivilegeAudit.authorized())return@synchronized PrivilegeAudit.snapshot(context).detail
        if(pending)return@synchronized "Restore the previous system preference first."
        if(ShieldState.status.value!="Stopped"&&!(managed&&ShieldState.nativeActive.value))return@synchronized "Stop NShield before starting."
        if(!NativeCore.available)return@synchronized "Native planner unavailable."
        return@synchronized try{
            val cm=context.getSystemService(ConnectivityManager::class.java)
            val active=cm.activeNetwork?.let{cm.getNetworkCapabilities(it)}
            if(active==null || !active.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                !active.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ||
                !active.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))return@synchronized "Connect to validated Wi-Fi first, with no system VPN active."
            val defaultBefore=cm.activeNetwork
            val mobileNetwork=leasedMobile?:ParallelLinkProbe.mobileNetwork(cm)
            val cellCaps=mobileNetwork?.let{cm.getNetworkCapabilities(it)}
            if(cellCaps==null||!cellCaps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)||!cellCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)||!cellCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))return@synchronized "Validated cellular link unavailable."
            val cell=cellCaps.linkDownstreamBandwidthKbps
            val byUid=AppCatalog.candidates(context,excluded)
            ShieldState.log("Accelerator inventory: eligible="+byUid.size+" optedOut="+excluded.size)
            if(byUid.size<2)return@synchronized "At least two eligible non-excluded apps are needed."
            val before=read()
            val existing=UidPreference.parse(before)?:return@synchronized "Existing policy could not be safely parsed."
            val fixed=existing.intersect(byUid.keys)
            val initialForeground=UsageDemand.recentlyForeground(context,byUid,System.currentTimeMillis())
            val protectedDefault=initialForeground?.minus(fixed)?:byUid.keys
            val blocker=AdaptiveLivePolicy.blocker(context,defaultBefore,mobileNetwork)
            val mayWrite=initialForeground!=null&&blocker==RoutingBlocker.NONE
            ShieldState.log("Routing admission: policy="+blocker.name+" foregroundEvidence="+(initialForeground!=null)+" protected="+protectedDefault.size)
            if(fixed.isEmpty()&&!mayWrite)return@synchronized if(blocker!=RoutingBlocker.NONE)blocker.detail
                else "Foreground evidence unavailable; allow Usage Access before changing routing."
            val planningUids=if(mayWrite)byUid.keys-protectedDefault else emptySet()
            if(fixed.size==byUid.size)return@synchronized "All eligible apps already prefer cellular; NShield will not overwrite existing preferences."
            val directions=UsageDemand.read(context,byUid.keys)
            val demand=directions?.totals()
            val calibration=ParallelLinkProbe.recent(defaultBefore,mobileNetwork)?.takeIf{
                android.os.SystemClock.elapsedRealtime()-it.measuredAt in 0L..180_000L
            }
            val calibrated=calibration?.weights()?.takeIf{it.size==2&&it.all{v->v>0}}
            val calibratedUp=calibration?.uploadRates()
            val estimate=calibrated?.let{AdaptiveCapacity.Estimate(it[0],it[1])}
                ?:AdaptiveCapacity.estimate(active.linkDownstreamBandwidthKbps,cell,ShieldState.wifiHealth.value?.httpsMs,ShieldState.mobileHealth.value?.httpsMs)
            ShieldState.log("Capacity source: "+if(calibrated!=null)"recent parallel transfer calibration" else "Android link estimates")
            ShieldState.log("System planner: Wi-Fi estimate="+active.linkDownstreamBandwidthKbps+" mobile estimate="+cell+" weights="+estimate.wifi+"/"+estimate.mobile+" usage="+(demand!=null))
            val baseWeights=intArrayOf(estimate.wifi,calibratedUp?.get(0)?:active.linkUpstreamBandwidthKbps.coerceAtLeast(0),estimate.mobile,calibratedUp?.get(1)?:cellCaps.linkUpstreamBandwidthKbps.coerceAtLeast(0))
            val weights=NativeCore.localWeights(defaultBefore?.networkHandle?:0L,mobileNetwork?.networkHandle?:0L,
                android.os.SystemClock.elapsedRealtime(),baseWeights[0],baseWeights[1],baseWeights[2],baseWeights[3])
                ?.takeIf{it.size==4&&it[0]>0&&it[2]>0&&it.all{v->v>=0}}?:baseWeights
            val wifiWeight=calibrated?.get(0)?:weights[0];val wifiUp=weights[1]
            val mobileWeight=calibrated?.get(1)?:weights[2];val mobileUp=weights[3]
            ShieldState.log("Rust local policy: down="+wifiWeight+"/"+mobileWeight+" up="+wifiUp+"/"+mobileUp+" learned="+(!weights.contentEquals(baseWeights))+" history="+(demand!=null))
            val uidList=planningUids.toIntArray()
            val planningFixed=fixed.intersect(planningUids).toIntArray()
            val directional=directions!=null&&wifiUp>0&&mobileUp>0
            val resultIds=when{
                !mayWrite->intArrayOf()
                directional->{
                    val all=byUid.keys.toIntArray()
                    NativeCore.distributeDirectionalProtected(all,all.map{directions!!.download[it]?:0L}.toLongArray(),
                        all.map{directions!!.upload[it]?:0L}.toLongArray(),fixed.toIntArray(),protectedDefault.toIntArray(),
                        wifiWeight,wifiUp,mobileWeight,mobileUp)
                }
                uidList.size<2->intArrayOf()
                demand!=null->NativeCore.distributeWeighted(uidList,uidList.map{demand[it]?:0L}.toLongArray(),planningFixed,wifiWeight,mobileWeight)
                else->NativeCore.distribute(uidList,planningFixed,wifiWeight,mobileWeight)
            }
            ShieldState.log("Allocation model: "+(if(directional)"directional including protected default demand" else "aggregate")+" upload estimates="+wifiUp+"/"+mobileUp)
            val ids=resultIds?.toSet()?:return@synchronized "Native planner failed."
            if(ids.isEmpty()){
                if(fixed.isEmpty()||fixed.size>=byUid.size||before==null)return@synchronized when{
                    !AdaptiveLivePolicy.communicationClear(context)->"Active communication protected; start again after it ends."
                    initialForeground==null->"Foreground evidence unavailable; allow Usage Access before changing routing."
                    blocker!=RoutingBlocker.NONE->blocker.detail
                    else->"No safe dual-network split."
                }
                if(read()!=before)return@synchronized "System preference changed externally; retry."
                if(!prefs.edit().putBoolean("pending",true).putBoolean("readOnly",true).putBoolean("absent",false).putString("before",before).putString("applied",before).commit())return@synchronized "Could not save session journal."
                if(read()!=before){clear();return@synchronized "System preference changed externally; retry."}
                ShieldState.routePlan.value=RoutePlan(fixed.size,byUid.size-fixed.size,"Existing Android preferences",true,RouteAssignments.build(byUid,emptySet(),fixed,demand))
                return@synchronized "Existing two-link preferences retained; no routing write required."
            }
            if(ids.any{it !in byUid||it in fixed||it in protectedDefault}||fixed.size+ids.size>=byUid.size)return@synchronized "Planner did not produce a safe two-link split."
            val selected=ids.map{byUid.getValue(it)}.toSet()
            // Verify the external policy did not change while building the plan.
            if(cm.activeNetwork!=defaultBefore||read()!=before)return@synchronized "Network or preference changed; retry."
            val result=apply(selected,excluded,managed,before,defaultBefore,mobileNetwork,ids,byUid)
            if(pending&&journalMatches()){
                ShieldState.routePlan.value=RoutePlan(fixed.size+ids.size,byUid.size-fixed.size-ids.size,if(directional)"Directional demand" else if(demand!=null)"Short + recent + daily demand" else "App count + link estimates",true,RouteAssignments.build(byUid,ids,fixed,demand),byUid.filterKeys{it in ids})
                ShieldState.log("System plan verified: mobile="+(fixed.size+ids.size)+" default="+(byUid.size-fixed.size-ids.size)+" demandPermille="+(DemandForecast.mobileSharePermille(ShieldState.routePlan.value?.apps.orEmpty())?:-1))
            }
            if(pending) result+" Initial split: "+(byUid.size-fixed.size-ids.size)+" default / "+(fixed.size+ids.size)+" cellular-preferred eligible apps. "+(if(cell==0)"Capacity unknown: Wi-Fi-first plan." else "Weighted by available link capacity.")
            else result
        }catch(_:Exception){"Automatic distribution failed; no verified acceleration. Check Restore if a journal exists."}
    }
    private fun apply(selected:Set<String>,excluded:Set<String>,managed:Boolean,expectedBefore:String?,expectedDefault:android.net.Network?,expectedMobile:android.net.Network?,expectedIds:Set<Int>,sampledApps:Map<Int,String>):String = synchronized(policyLock) {
        if(!permitted||!PrivilegeAudit.authorized())return@synchronized PrivilegeAudit.snapshot(context).detail
        if(pending)return@synchronized "Restore the previous system preference first."
        if(ShieldState.status.value!="Stopped"&&!(managed&&ShieldState.nativeActive.value))return@synchronized "Stop NShield before applying."
        val filtered=selected-excluded-context.packageName
        val ids=selectionUids(filtered)
        if(ids.isEmpty()||ids.size!=filtered.size||ids!=expectedIds)return@synchronized "Select supported, installed apps with unique UIDs."
        val blocked=selectionUids(excluded)
        return@synchronized try{
            val before=read()
            if(before!=expectedBefore||context.getSystemService(ConnectivityManager::class.java).activeNetwork!=expectedDefault)return@synchronized "Network or preference changed; retry."
            val next=UidPreference.merge(before,ids,blocked)?:return@synchronized "Existing policy could not be safely merged."
            if(UidPreference.parse(before)==UidPreference.parse(next))return@synchronized "These apps already prefer mobile data. No change made."
            // Journal before mutation, including whether setting was absent.
            if(next.length>16384)return@synchronized "Routing preference too large."
            val foreground=UsageDemand.recentlyForeground(context,sampledApps,System.currentTimeMillis())
            if(!ShieldRun.enabled.value||foreground==null||ids.any{it in foreground}||!AdaptiveLivePolicy.communicationClear(context))return@synchronized "Active or unknown foreground protected; no write made."
            if(!prefs.edit().putBoolean("pending",true).putBoolean("readOnly",false).putBoolean("absent",before==null)
                .putString("before",before?:"").putString("applied",next).commit())return@synchronized "Could not save rollback journal."
            if(read()!=before||context.getSystemService(ConnectivityManager::class.java).activeNetwork!=expectedDefault||selectionUids(filtered)!=expectedIds){clear();return@synchronized "Network, app identity or preference changed; no write made."}
            val finalBlocker=AdaptiveLivePolicy.blocker(context,expectedDefault,expectedMobile)
            if(finalBlocker!=RoutingBlocker.NONE){
                clear();ShieldState.log("Routing write blocked: "+finalBlocker.name)
                return@synchronized finalBlocker.detail
            }
            if(!Settings.Secure.putString(resolver,UidPreference.KEY,next)||read()!=next){
                return@synchronized "Write or verification failed. Use Restore to resolve the saved journal."
            }
            // The complete automatic plan is published by applyAutomatic after verification.
            "System preference saved for "+ids.size+" apps; verify actual traffic on device."
        }catch(_:Exception){"System rejected the setting. Check Restore if a journal exists."}
    }
    /** One controlled preference change, retaining the original session
     * journal. Persist both possible values BEFORE the write, so process
     * death between the write and journal finalization is recoverable. */
    internal fun rebalance(excluded:Set<String>,wifi:android.net.Network,mobile:android.net.Network,
                           demand:LiveDemand,foreground:Set<Int>,sampledApps:Map<Int,String>,nextMove:Long):LiveResult=synchronized(policyLock){
        if(!pending||!permitted||!PrivilegeAudit.authorized()||!journalMatches()||!ownedAppsStillValid())return@synchronized LiveResult.UNSAFE
        if(prefs.getBoolean("readOnly",false))return@synchronized LiveResult.UNCHANGED
        val plan=ShieldState.routePlan.value?:return@synchronized LiveResult.UNSAFE
        val cm=context.getSystemService(ConnectivityManager::class.java)
        fun healthy(n:android.net.Network,transport:Int):NetworkCapabilities?=cm.getNetworkCapabilities(n)?.takeIf{
            it.hasTransport(transport)&&it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)&&it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }
        val wc=healthy(wifi,NetworkCapabilities.TRANSPORT_WIFI)?:return@synchronized LiveResult.UNCHANGED
        val mc=healthy(mobile,NetworkCapabilities.TRANSPORT_CELLULAR)?:return@synchronized LiveResult.UNCHANGED
        if(cm.activeNetwork!=wifi)return@synchronized LiveResult.UNCHANGED
        val byUid=AppCatalog.candidates(context,excluded)
        if(byUid.size<2||byUid!=sampledApps)return@synchronized LiveResult.UNCHANGED
        val original=if(prefs.getBoolean("absent",false))null else prefs.getString("before","")
        val fixed=UidPreference.parse(original)?:return@synchronized LiveResult.UNSAFE
        val applied=prefs.getString("applied",null)?:return@synchronized LiveResult.UNSAFE
        val current=UidPreference.parse(applied)?:return@synchronized LiveResult.UNSAFE
        val owned=current-fixed
        if(owned!=plan.ownedIdentities.keys||!current.containsAll(fixed))return@synchronized LiveResult.UNSAFE
        // New installs/UID reuse must not inherit stale traffic evidence.
        val known=plan.apps.map{it.pkg}.toSet()
        if(byUid.values.toSet()!=known)return@synchronized LiveResult.UNCHANGED
        val ids=byUid.keys.sorted()
        val locked=(fixed+foreground+demand.busy).intersect(byUid.keys)
        val now=android.os.SystemClock.elapsedRealtime()
        val blocker=AdaptiveLivePolicy.blocker(context,wifi,mobile)
        val allowed=blocker==RoutingBlocker.NONE
        if(!allowed){ShieldState.allocationStatus.value=blocker.detail;return@synchronized LiveResult.UNCHANGED}
        val links=AdaptiveLivePolicy.evidence(wifi,mobile,demand.epoch,now)
            ?:run{ShieldState.allocationStatus.value=AllocationReasons.label(4);return@synchronized LiveResult.UNCHANGED}
        // No verified per-UID workload classification from Android; unknown stays conservative.
        val result=try{NativeCore.recommendDemand(demand.epoch,demand.observedAt,now,nextMove,
            current.intersect(byUid.keys).toIntArray(),fixed.intersect(byUid.keys).toIntArray(),
            foreground.intersect(byUid.keys).toIntArray(),IntArray(ids.size),links,allowed)}catch(_:LinkageError){null}
        if(result==null||result.size!=2||result[1] !in 1..9){ShieldState.allocationStatus.value=AllocationReasons.label(0);return@synchronized LiveResult.UNCHANGED}
        ShieldState.allocationStatus.value=AllocationReasons.label(result[1])
        val move=result[0]
        if(move==0)return@synchronized LiveResult.UNCHANGED
        if(result[1] !in 8..9)return@synchronized LiveResult.UNSAFE
        val uid=kotlin.math.abs(move);val pkg=byUid[uid]?:return@synchronized LiveResult.UNSAFE
        if(uid in locked||uid !in 10000..19999||selectionUids(setOf(pkg))!=setOf(uid))return@synchronized LiveResult.UNSAFE
        val nextOwned=if(move>0&&uid !in current)owned+uid else if(move<0&&uid in owned)owned-uid else return@synchronized LiveResult.UNSAFE
        val nextSet=fixed+nextOwned
        val count=nextSet.intersect(byUid.keys).size
        if(count !in 1 until byUid.size)return@synchronized LiveResult.UNCHANGED
        val next=UidPreference.encode(nextSet)
        if(next.length>16384)return@synchronized LiveResult.UNCHANGED
        val before=read()
        if(!UidPreference.canRestore(before,applied)||cm.activeNetwork!=wifi||!PrivilegeAudit.authorized()||
            healthy(wifi,NetworkCapabilities.TRANSPORT_WIFI)==null||healthy(mobile,NetworkCapabilities.TRANSPORT_CELLULAR)==null||
            !ownedAppsStillValid()||selectionUids(setOf(pkg))!=setOf(uid))return@synchronized LiveResult.UNSAFE
        val latestForeground=UsageDemand.recentlyForeground(context,byUid,System.currentTimeMillis())
        if(latestForeground==null||uid in latestForeground||!AdaptiveLivePolicy.permitted(context,wifi,mobile)){
            ShieldState.allocationStatus.value=AllocationReasons.label(2);return@synchronized LiveResult.UNCHANGED
        }
        // On failure keep both old/new journal values; restore() refuses
        // unrelated external changes and accepts either owned policy.
        if(!prefs.edit().putString("transitionFrom",applied).putString("applied",next).commit())return@synchronized LiveResult.UNSAFE
        if(read()!=before||cm.activeNetwork!=wifi||!PrivilegeAudit.authorized()||selectionUids(setOf(pkg))!=setOf(uid)){
            // If another writer changed the policy, leave the journal intact.
            return@synchronized LiveResult.UNSAFE
        }
        if(!AdaptiveLivePolicy.permitted(context,wifi,mobile)){
            if(!prefs.edit().putString("applied",applied).remove("transitionFrom").commit())return@synchronized LiveResult.UNSAFE
            ShieldState.allocationStatus.value=AllocationReasons.label(6);return@synchronized LiveResult.UNCHANGED
        }
        if(!Settings.Secure.putString(resolver,UidPreference.KEY,next)||read()!=next)return@synchronized LiveResult.UNSAFE
        if(!prefs.edit().remove("transitionFrom").commit())return@synchronized LiveResult.UNSAFE
        ShieldState.routePlan.value=RoutePlan(count,byUid.size-count,"Adaptive recent demand",true,
            RouteAssignments.build(byUid,nextOwned,fixed.intersect(byUid.keys),demand.predicted.totals()),byUid.filterKeys{it in nextOwned})
        ShieldState.log("Live allocation: one idle-candidate preference updated; mobile="+count+" default="+(byUid.size-count))
        LiveResult.APPLIED
    }

    fun restore():String = synchronized(policyLock) {
        if(!pending)return@synchronized "No saved NShield system policy."
        if(prefs.getBoolean("readOnly",false))return@synchronized if(clear())"Read-only routing session closed; existing preferences unchanged." else "Could not clear session journal."
        if(!permitted)return@synchronized "Write secure settings required to restore."
        return@synchronized try{
            val original=if(prefs.getBoolean("absent",false))null else prefs.getString("before","")
            val applied=prefs.getString("applied",null)?:return@synchronized "Invalid rollback journal."
            val current=read()
            if(current==original){return@synchronized if(clear())"Original system preference already restored." else "Original routing restored; rollback journal could not be cleared."}
            val transition=prefs.getString("transitionFrom",null)
            if(!UidPreference.canRestoreTransition(current,applied,transition))return@synchronized "System policy changed externally. Refusing to overwrite it."
            if(Settings.Secure.putString(resolver,UidPreference.KEY,original)&&read()==original){
                if(clear())"Original system preference restored." else "Original routing restored; rollback journal could not be cleared."
            }else "Restore failed; saved journal retained."
        }catch(_:Exception){"Restore failed; saved journal retained."}
    }
    /** Re-check only NShield-owned app identities. Never reinterpret a reused UID. */
    internal fun ownedAppsStillValid():Boolean=synchronized(policyLock){
        val plan=ShieldState.routePlan.value?:return@synchronized false
        plan.ownedIdentities.all{(uid,pkg)->selectionUids(setOf(pkg))==setOf(uid)}
    }
    fun journalMatches():Boolean=synchronized(policyLock){runCatching{pending&&prefs.getString("applied",null)?.let{UidPreference.canRestore(read(),it)}==true}.getOrDefault(false)}
    internal fun expectedPolicy():Set<Int> = synchronized(policyLock){if(pending)UidPreference.parse(prefs.getString("applied",null))?:emptySet() else emptySet()}
    private fun clear():Boolean=prefs.edit().clear().commit()
}
