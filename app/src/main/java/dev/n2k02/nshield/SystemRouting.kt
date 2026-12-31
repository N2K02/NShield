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
        "android.permission.NETWORK_STACK","android.permission.DUMP")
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
        return PrivilegeState(connection,canWrite(c),Build.VERSION.SDK_INT>=33&&Process.myUid() in 10000..19999,grants)
    }
    fun request(){if(Shizuku.pingBinder()&&Shizuku.getUid()==2000&&!authorized())Shizuku.requestPermission(710)}
    fun canWrite(c:Context)=c.checkSelfPermission(WRITE)==PackageManager.PERMISSION_GRANTED
    suspend fun grant(c:Context):Boolean {
        if(!authorized()||Process.myUid() !in 10000..19999||
            runCatching{Shizuku.checkRemotePermission(WRITE)}.getOrDefault(-1)!=PackageManager.PERMISSION_GRANTED)return false
        val args=Shizuku.UserServiceArgs(ComponentName(c,NetworkGrantService::class.java))
            .processNameSuffix("network_grant").version(2).daemon(false)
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
    /** Initial app-count distribution, weighted by Android's advertised link
     * estimates. No rate or byte limits. No auto rewrite of existing sockets. */
    @Synchronized fun applyAutomatic(excluded:Set<String>,managed:Boolean=false):String {
        if(!permitted||!PrivilegeAudit.authorized())return PrivilegeAudit.snapshot(context).detail
        if(pending)return "Restore the previous system preference first."
        if(ShieldState.status.value!="Stopped"&&!(managed&&ShieldState.nativeActive.value))return "Stop NShield VPN before starting."
        if(!NativeCore.available)return "Native planner unavailable."
        return try{
            val cm=context.getSystemService(ConnectivityManager::class.java)
            val active=cm.activeNetwork?.let{cm.getNetworkCapabilities(it)}
            if(active==null || !active.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                !active.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ||
                !active.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))return "Connect to validated Wi-Fi first, with no system VPN active."
            val cell=cm.allNetworks.mapNotNull{cm.getNetworkCapabilities(it)}
                .filter{it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)&&it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)&&it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)}
                .maxOfOrNull{it.linkDownstreamBandwidthKbps}?:0
            val pm=context.packageManager
            val packages=pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)
                .map{it.activityInfo.packageName}.distinct().filter{it !in excluded&&it!=context.packageName}
            val byUid=packages.mapNotNull{p->selectionUids(setOf(p)).singleOrNull()?.let{it to p}}.toMap()
            if(byUid.size<2)return "At least two eligible non-excluded apps are needed."
            val before=read()
            val existing=UidPreference.parse(before)?:return "Existing policy could not be safely parsed."
            val fixed=existing.intersect(byUid.keys)
            if(fixed.size==byUid.size)return "All eligible apps already prefer cellular; NShield will not overwrite existing preferences."
            val usageEnabled=context.getSharedPreferences("shield",Context.MODE_PRIVATE).getBoolean("usageAware",false)
            val demand=if(usageEnabled)UsageDemand.read(context,byUid.keys)else null
            val uidList=byUid.keys.toIntArray()
            val resultIds=if(demand!=null)NativeCore.distributeWeighted(uidList,uidList.map{demand[it]?:0L}.toLongArray(),fixed.toIntArray(),active.linkDownstreamBandwidthKbps,cell)
                else NativeCore.distribute(uidList,fixed.toIntArray(),active.linkDownstreamBandwidthKbps,cell)
            val ids=resultIds?.toSet()?:return "Native planner failed."
            if(ids.isEmpty())return "Existing preferences already meet the initial app-count target. No change made."
            if(ids.any{it !in byUid||it in fixed}||fixed.size+ids.size>=byUid.size)return "Planner did not produce a safe two-link split."
            val selected=ids.map{byUid.getValue(it)}.toSet()
            // Verify the external policy did not change while building the plan.
            if(read()!=before)return "System preference changed externally; retry."
            val result=apply(selected,excluded,managed)
            if(pending&&journalMatches()){
                ShieldState.routePlan.value=RoutePlan(fixed.size+ids.size,byUid.size-fixed.size-ids.size,if(demand!=null)"Recent traffic demand" else "App count + link estimates",true,RouteAssignments.build(byUid,ids,fixed,demand))
                ShieldState.log("System plan verified: mobile="+(fixed.size+ids.size)+" default="+(byUid.size-fixed.size-ids.size))
            }
            if(pending) result+" Initial split: "+(byUid.size-fixed.size-ids.size)+" default / "+(fixed.size+ids.size)+" cellular-preferred eligible apps. "+(if(cell==0)"Cellular capacity unknown: equal-weight plan." else "Weighted by Android link estimates.")
            else result
        }catch(_:Exception){"Automatic distribution failed; no verified acceleration. Check Restore if a journal exists."}
    }
    @Synchronized fun apply(selected:Set<String>,excluded:Set<String>,managed:Boolean=false):String {
        if(!permitted||!PrivilegeAudit.authorized())return PrivilegeAudit.snapshot(context).detail
        if(pending)return "Restore the previous system preference first."
        if(ShieldState.status.value!="Stopped"&&!(managed&&ShieldState.nativeActive.value))return "Stop NShield VPN before applying."
        val filtered=selected-excluded-context.packageName
        val ids=selectionUids(filtered)
        if(ids.isEmpty()||ids.size!=filtered.size)return "Select supported, installed apps with unique UIDs."
        val blocked=selectionUids(excluded)
        return try{
            val before=read()
            val next=UidPreference.merge(before,ids,blocked)?:return "Existing policy could not be safely merged."
            if(UidPreference.parse(before)==UidPreference.parse(next))return "These apps already prefer mobile data. No change made."
            // Journal before mutation, including whether setting was absent.
            if(!prefs.edit().putBoolean("pending",true).putBoolean("absent",before==null)
                .putString("before",before?:"").putString("applied",next).commit())return "Could not save rollback journal."
            if(read()!=before){clear();return "System preference changed externally; no write made."}
            if(!Settings.Secure.putString(resolver,UidPreference.KEY,next)||read()!=next){
                return "Write or verification failed. Use Restore to resolve the saved journal."
            }
            val existing=UidPreference.parse(before).orEmpty()
            val byUid=filtered.mapNotNull{p->selectionUids(setOf(p)).singleOrNull()?.let{it to p}}.toMap()
            ShieldState.routePlan.value=RoutePlan(ids.size,-1,"Manual preference",true,RouteAssignments.build(byUid,ids,existing,null))
            "System preference saved for "+ids.size+" apps; verify actual traffic on device."
        }catch(_:Exception){"System rejected the setting. Check Restore if a journal exists."}
    }
    @Synchronized fun restore():String {
        if(!pending)return "No saved NShield system policy."
        if(!permitted)return "Write secure settings required to restore."
        return try{
            val original=if(prefs.getBoolean("absent",false))null else prefs.getString("before","")
            val applied=prefs.getString("applied",null)?:return "Invalid rollback journal."
            val current=read()
            if(current==original){return if(clear())"Original system preference already restored." else "Original routing restored; rollback journal could not be cleared."}
            if(!UidPreference.canRestore(current,applied))return "System policy changed externally. Refusing to overwrite it."
            if(Settings.Secure.putString(resolver,UidPreference.KEY,original)&&read()==original){
                if(clear())"Original system preference restored." else "Original routing restored; rollback journal could not be cleared."
            }else "Restore failed; saved journal retained."
        }catch(_:Exception){"Restore failed; saved journal retained."}
    }
    fun journalMatches():Boolean=runCatching{pending&&prefs.getString("applied",null)?.let{UidPreference.canRestore(read(),it)}==true}.getOrDefault(false)
    internal fun expectedPolicy():Set<Int> = if(pending)UidPreference.parse(prefs.getString("applied",null))?:emptySet() else emptySet()
    private fun clear():Boolean=prefs.edit().clear().commit()
}
