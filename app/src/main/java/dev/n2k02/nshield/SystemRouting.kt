package dev.n2k02.nshield

import android.content.ComponentName
import android.content.Context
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
    fun canRestore(current:String?,applied:String):Boolean=current==applied
}

object PrivilegeAudit {
    const val WRITE="android.permission.WRITE_SECURE_SETTINGS"
    private val names=listOf(WRITE,"android.permission.NETWORK_SETTINGS",
        "android.permission.CONNECTIVITY_INTERNAL","android.permission.MANAGE_NETWORK_POLICY",
        "android.permission.NETWORK_STACK","android.permission.DUMP")
    fun authorized():Boolean=runCatching{Shizuku.pingBinder()&&Shizuku.getUid()==2000&&Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED}.getOrDefault(false)
    fun summary():List<String> {
        if(!runCatching{Shizuku.pingBinder()}.getOrDefault(false))return listOf("Shizuku unavailable")
        if(!authorized())return listOf("Shell UID 2000 authorization required")
        return listOf("Shizuku shell UID 2000") + names.map { p ->
            val result=runCatching{Shizuku.checkRemotePermission(p)}.getOrNull()
            p.substringAfterLast('.')+": "+when(result){PackageManager.PERMISSION_GRANTED->"granted";PackageManager.PERMISSION_DENIED->"denied";else->"unknown"}
        }
    }
    fun request(){if(Shizuku.pingBinder()&&Shizuku.getUid()==2000&&!authorized())Shizuku.requestPermission(710)}
    fun canWrite(c:Context)=c.checkSelfPermission(WRITE)==PackageManager.PERMISSION_GRANTED
    suspend fun grant(c:Context):Boolean {
        if(!authorized()||Process.myUid() !in 10000..19999||
            runCatching{Shizuku.checkRemotePermission(WRITE)}.getOrDefault(-1)!=PackageManager.PERMISSION_GRANTED)return false
        val args=Shizuku.UserServiceArgs(ComponentName(c,NetworkGrantService::class.java))
            .processNameSuffix("network_grant").version(1).daemon(false)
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
    @Synchronized fun apply(selected:Set<String>,excluded:Set<String>):String {
        if(!permitted||!PrivilegeAudit.authorized())return "Authorize Shizuku and grant Write secure settings first."
        if(pending)return "Restore the previous system preference first."
        if(ShieldState.status.value!="Stopped")return "Stop NShield VPN before applying."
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
            if(current==original){clear();return "Original system preference already restored."}
            if(!UidPreference.canRestore(current,applied))return "System policy changed externally. Refusing to overwrite it."
            if(Settings.Secure.putString(resolver,UidPreference.KEY,original)&&read()==original){
                clear();"Original system preference restored."
            }else "Restore failed; saved journal retained."
        }catch(_:Exception){"Restore failed; saved journal retained."}
    }
    private fun clear(){prefs.edit().clear().commit()}
}
