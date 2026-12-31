package dev.n2k02.nshield

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Parcel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

internal enum class RoutingAuditResult(val label:String){
    NOT_CHECKED("Not checked"),
    CELLULAR("Android cellular preference confirmed"),
    FALLBACK("Android reports another default network"),
    NO_SERVICE("Android reports no route for preferred apps"),
    NOT_APPLIED("Android preference does not match saved policy"),
    UNAVAILABLE("Framework route audit unavailable");
    val unhealthy get()=this==NO_SERVICE||this==NOT_APPLIED
}
internal object RoutingAuditParser{
    fun parse(text:String,expected:Set<Int>,mobileId:Int):RoutingAuditResult{
        if(expected.isEmpty()||mobileId<=0)return RoutingAuditResult.UNAVAILABLE
        if(!text.contains("Current Networks:"))return RoutingAuditResult.UNAVAILABLE
        val section=text.substringAfter("Current network preferences:","").substringBefore("Current Networks:")
        if(section.isBlank())return RoutingAuditResult.UNAVAILABLE
        val marker="Mobile data preferred UIDs:"
        val uidLines=section.lineSequence().dropWhile{!it.trim().startsWith(marker)}.iterator()
        if(!uidLines.hasNext())return RoutingAuditResult.UNAVAILABLE
        val header=uidLines.next().trim().substringAfter(marker).trim()
        val line=header.ifEmpty{if(uidLines.hasNext())uidLines.next().trim()else ""}
        if(line.length>65536||line.length<2||!((line.startsWith("{")&&line.endsWith("}"))||(line.startsWith("[")&&line.endsWith("]"))))return RoutingAuditResult.UNAVAILABLE
        val body=line.substring(1,line.length-1).trim()
        val actual=if(body.isEmpty())emptySet()else body.split(',').map{it.trim().toIntOrNull()?:return RoutingAuditResult.UNAVAILABLE}.toSet()
        if(actual!=expected)return RoutingAuditResult.NOT_APPLIED
        val routes=section.lineSequence().filter{it.contains("Preference order: 30 ")||it.trimEnd().endsWith("Preference order: 30")}
            .map{it.substringAfter("Satisfier: [","").substringBefore("]")}.toList()
        if(routes.isEmpty()||routes.any{it.isBlank()})return RoutingAuditResult.UNAVAILABLE
        // Some framework builds split one preference into several requests.
        if(routes.any{it=="null"||it=="no service network"})return RoutingAuditResult.NO_SERVICE
        if(routes.any{it.toIntOrNull()==null})return RoutingAuditResult.UNAVAILABLE
        if(routes.distinct().size>1)return RoutingAuditResult.FALLBACK
        return when(val selected=routes.first()){
            "null","no service network"->RoutingAuditResult.NO_SERVICE
            mobileId.toString()->RoutingAuditResult.CELLULAR
            else->if(selected.toIntOrNull()!=null)RoutingAuditResult.FALLBACK else RoutingAuditResult.UNAVAILABLE
        }
    }
}
internal object RoutingAudit {
    suspend fun inspect(c:Context,expected:Set<Int>,mobileId:Int):RoutingAuditResult {
        if(expected.isEmpty()||expected.size>4096||mobileId<=0){ShieldState.log("Route audit: invalid expected policy or network id");return RoutingAuditResult.UNAVAILABLE}
        if(!PrivilegeAudit.authorized()){ShieldState.log("Route audit: Shizuku unauthorized");return RoutingAuditResult.UNAVAILABLE}
        // The fixed shell service reports its actual DUMP result; a remote precheck can be inconclusive.
        val args=Shizuku.UserServiceArgs(ComponentName(c,NetworkGrantService::class.java))
            .processNameSuffix("network_grant").version(3).daemon(false)
        val pending=CompletableDeferred<IBinder>()
        val connection=object:ServiceConnection{
            override fun onServiceConnected(name:ComponentName,service:IBinder){pending.complete(service)}
            override fun onServiceDisconnected(name:ComponentName){pending.completeExceptionally(IllegalStateException("Audit service disconnected"))}
        }
        return try{
            Shizuku.bindUserService(args,connection)
            val binder=withTimeoutOrNull(8000){pending.await()}?:run{ShieldState.log("Route audit: service bind timeout");return RoutingAuditResult.UNAVAILABLE}
            withContext(Dispatchers.IO){
                val data=Parcel.obtain();val reply=Parcel.obtain()
                try{
                    data.writeInterfaceToken(NetworkGrantService.DESCRIPTOR)
                    data.writeIntArray(expected.sorted().toIntArray());data.writeInt(mobileId)
                    if(!binder.transact(NetworkGrantService.AUDIT,data,reply,0)){ShieldState.log("Route audit: unsupported transaction");return@withContext RoutingAuditResult.UNAVAILABLE}
                    reply.readException()
                    val result=RoutingAuditResult.entries.getOrNull(reply.readInt())?:RoutingAuditResult.UNAVAILABLE
                    if(reply.dataAvail()>0)ShieldState.log("Route audit: "+(reply.readString()?:"no detail").take(100))
                    result
                }finally{data.recycle();reply.recycle()}
            }
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){ShieldState.log("Route audit: "+e.javaClass.simpleName);RoutingAuditResult.UNAVAILABLE}
        finally{runCatching{Shizuku.unbindUserService(args,connection,true)}}
    }
}
