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
}

object PrivilegeAudit {
    const val WRITE="android.permission.WRITE_SECURE_SETTINGS"
    private val names=listOf(WRITE,"android.permission.NETWORK_SETTINGS",
        "android.permission.CONNECTIVITY_INTERNAL","android.permission.MANAGE_NETWORK_POLICY",
        "android.permission.NETWORK_STACK","android.permission.DUMP","android.permission.NETWORK_FACTORY",
        "android.permission.MANAGE_TEST_NETWORKS","android.permission.CREATE_APP_SPECIFIC_NETWORK")
    fun authorized():Boolean=runCatching{Shizuku.pingBinder()&&Shizuku.getUid()==2000&&Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED}.getOrDefault(false)
    internal fun snapshot(c:Context):PrivilegeState {
        val connection=runCatching{
            when{
                !Shizuku.pingBinder()->ShellConnection.OFFLINE
                Shizuku.getUid()!=2000->ShellConnection.UNSUPPORTED
                Shizuku.checkSelfPermission()!=PackageManager.PERMISSION_GRANTED->ShellConnection.UNAUTHORIZED
                else->ShellConnection.AUTHORIZED
            }
        }.getOrDefault(ShellConnection.OFFLINE)
        val grants=if(connection==ShellConnection.AUTHORIZED) names.map{p->
            val result=runCatching{Shizuku.checkRemotePermission(p)}.getOrNull()
            ShellGrant(p.substringAfterLast('.'),when(result){
                PackageManager.PERMISSION_GRANTED->true
                PackageManager.PERMISSION_DENIED->false
                else->null
            })
        }else emptyList()
        return PrivilegeState(connection,canWrite(c),Build.VERSION.SDK_INT>=33&&Process.myUid() in 10000..19999,grants,UsageDemand.allowed(c))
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
            val uid=info.uid
            // Reject system, secondary-user and shared UIDs; no routing other
            // apps accidentally through an aliased UID.
            if(uid !in 10000..19999 || uid==Process.myUid()||
                pm.getPackagesForUid(uid)?.toSet()!=setOf(pkg))null else uid
        }.toSet()
    }
    /** Read-only snapshot for the app list. Never modifies the policy. */
    internal fun appRoutingSnapshot():AppRoutingSnapshot = synchronized(policyLock){
        val cm=context.getSystemService(ConnectivityManager::class.java)
        val caps=cm.activeNetwork?.let{cm.getNetworkCapabilities(it)}
        val normal=when{
            caps==null||!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)||!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)->AppConnection.UNKNOWN
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)->AppConnection.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)->AppConnection.MOBILE
            else->AppConnection.UNKNOWN
        }
        val preferred=runCatching{UidPreference.parse(read())}.getOrNull()
        val plan=ShieldState.routePlan.value
        val active=ShieldState.nativeActive.value
        val stable=active&&ShieldState.status.value=="System routing active"&&plan?.settingsVerified==true&&journalMatches()&&normal==AppConnection.WIFI
        val managed=if(stable)plan!!.apps.filter{it.preference==RoutePreference.MOBILE}.map{it.pkg}.toSet()else emptySet()
        AppRoutingSnapshot(preferred,normal,managed,(pending||active)&&!stable)
    }
    /** Initial app-count distribution, weighted by Android's advertised link
     * estimates. No rate or byte limits. No auto rewrite of existing sockets. */
    fun applyAutomatic(excluded:Set<String>,managed:Boolean=false):String = synchronized(policyLock) {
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
            val mobileNetwork=ParallelLinkProbe.mobileNetwork(cm)
            val cell=mobileNetwork?.let{cm.getNetworkCapabilities(it)?.linkDownstreamBandwidthKbps}?:0
            val pm=context.packageManager
            val packages=pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)
                .map{it.activityInfo.packageName}.distinct().filter{it !in excluded&&it!=context.packageName}
            val byUid=packages.mapNotNull{p->selectionUids(setOf(p)).singleOrNull()?.let{it to p}}.toMap()
            if(byUid.size<2)return@synchronized "At least two eligible non-excluded apps are needed."
            val before=read()
            val existing=UidPreference.parse(before)?:return@synchronized "Existing policy could not be safely parsed."
            val fixed=existing.intersect(byUid.keys)
            if(fixed.size==byUid.size)return@synchronized "All eligible apps already prefer cellular; NShield will not overwrite existing preferences."
            val demand=UsageDemand.read(context,byUid.keys)
            val calibrated=ParallelLinkProbe.recent(defaultBefore,mobileNetwork)?.weights()?.takeIf{it.size==2&&it.all{v->v>0}}
            val estimate=calibrated?.let{AdaptiveCapacity.Estimate(it[0],it[1])}
                ?:AdaptiveCapacity.estimate(active.linkDownstreamBandwidthKbps,cell,ShieldState.wifiHealth.value?.httpsMs,ShieldState.mobileHealth.value?.httpsMs)
            ShieldState.log("Capacity source: "+if(calibrated!=null)"recent parallel transfer calibration" else "Android link estimates")
            ShieldState.log("System planner: Wi-Fi estimate="+active.linkDownstreamBandwidthKbps+" mobile estimate="+cell+" weights="+estimate.wifi+"/"+estimate.mobile+" usage="+(demand!=null))
            val learned=if(demand!=null&&calibrated==null)FeedbackStore(context).weight(active.linkDownstreamBandwidthKbps,cell)else 100
            val wifiWeight=FeedbackPolicy.boost(estimate.wifi,learned)
            ShieldState.log("Adaptive policy: next-session Wi-Fi weight="+learned+"%; history="+(demand!=null))
            val uidList=byUid.keys.toIntArray()
            val resultIds=if(demand!=null)NativeCore.distributeWeighted(uidList,uidList.map{demand[it]?:0L}.toLongArray(),fixed.toIntArray(),wifiWeight,estimate.mobile)
                else NativeCore.distribute(uidList,fixed.toIntArray(),wifiWeight,estimate.mobile)
            val ids=resultIds?.toSet()?:return@synchronized "Native planner failed."
            if(ids.isEmpty()){
                if(fixed.isEmpty()||fixed.size>=byUid.size||before==null)return@synchronized "No safe dual-network split."
                if(read()!=before)return@synchronized "System preference changed externally; retry."
                if(!prefs.edit().putBoolean("pending",true).putBoolean("readOnly",true).putBoolean("absent",false).putString("before",before).putString("applied",before).commit())return@synchronized "Could not save session journal."
                if(read()!=before){clear();return@synchronized "System preference changed externally; retry."}
                ShieldState.routePlan.value=RoutePlan(fixed.size,byUid.size-fixed.size,"Existing Android preferences",true,RouteAssignments.build(byUid,emptySet(),fixed,demand))
                return@synchronized "Existing two-link preferences retained; no routing write required."
            }
            if(ids.any{it !in byUid||it in fixed}||fixed.size+ids.size>=byUid.size)return@synchronized "Planner did not produce a safe two-link split."
            val selected=ids.map{byUid.getValue(it)}.toSet()
            // Verify the external policy did not change while building the plan.
            if(cm.activeNetwork!=defaultBefore||read()!=before)return@synchronized "Network or preference changed; retry."
            val result=apply(selected,excluded,managed,before,defaultBefore,ids)
            if(pending&&journalMatches()){
                ShieldState.routePlan.value=RoutePlan(fixed.size+ids.size,byUid.size-fixed.size-ids.size,if(demand!=null)"Recent traffic demand" else "App count + link estimates",true,RouteAssignments.build(byUid,ids,fixed,demand))
                ShieldState.log("System plan verified: mobile="+(fixed.size+ids.size)+" default="+(byUid.size-fixed.size-ids.size))
            }
            if(pending) result+" Initial split: "+(byUid.size-fixed.size-ids.size)+" default / "+(fixed.size+ids.size)+" cellular-preferred eligible apps. "+(if(cell==0)"Capacity unknown: Wi-Fi-first plan." else "Weighted by link estimates and Wi-Fi preference.")
            else result
        }catch(_:Exception){"Automatic distribution failed; no verified acceleration. Check Restore if a journal exists."}
    }
    private fun apply(selected:Set<String>,excluded:Set<String>,managed:Boolean,expectedBefore:String?,expectedDefault:android.net.Network?,expectedIds:Set<Int>):String = synchronized(policyLock) {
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
            if(!prefs.edit().putBoolean("pending",true).putBoolean("readOnly",false).putBoolean("absent",before==null)
                .putString("before",before?:"").putString("applied",next).commit())return@synchronized "Could not save rollback journal."
            if(read()!=before||context.getSystemService(ConnectivityManager::class.java).activeNetwork!=expectedDefault||selectionUids(filtered)!=expectedIds){clear();return@synchronized "Network, app identity or preference changed; no write made."}
            if(!Settings.Secure.putString(resolver,UidPreference.KEY,next)||read()!=next){
                return@synchronized "Write or verification failed. Use Restore to resolve the saved journal."
            }
            // The complete automatic plan is published by applyAutomatic after verification.
            "System preference saved for "+ids.size+" apps; verify actual traffic on device."
        }catch(_:Exception){"System rejected the setting. Check Restore if a journal exists."}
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
            if(!UidPreference.canRestore(current,applied))return@synchronized "System policy changed externally. Refusing to overwrite it."
            if(Settings.Secure.putString(resolver,UidPreference.KEY,original)&&read()==original){
                if(clear())"Original system preference restored." else "Original routing restored; rollback journal could not be cleared."
            }else "Restore failed; saved journal retained."
        }catch(_:Exception){"Restore failed; saved journal retained."}
    }
    fun journalMatches():Boolean=synchronized(policyLock){runCatching{pending&&prefs.getString("applied",null)?.let{UidPreference.canRestore(read(),it)}==true}.getOrDefault(false)}
    internal fun expectedPolicy():Set<Int> = synchronized(policyLock){if(pending)UidPreference.parse(prefs.getString("applied",null))?:emptySet() else emptySet()}
    private fun clear():Boolean=prefs.edit().clear().commit()
}
