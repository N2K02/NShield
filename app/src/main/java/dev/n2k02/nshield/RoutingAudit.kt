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

internal object RoutingAudit {
    suspend fun inspect(c:Context,expected:Set<Int>,mobileId:Int):RoutingAuditEvidence {
        if(expected.isEmpty()||expected.size>4096||mobileId<=0)return RoutingAuditEvidence.unavailable(AuditReason.INVALID_INPUT,expected.size)
        if(!PrivilegeAudit.authorized())return RoutingAuditEvidence.unavailable(AuditReason.SHELL_UNAUTHORIZED,expected.size)
        // The fixed shell service reports its actual DUMP result; a remote precheck can be inconclusive.
        val args=Shizuku.UserServiceArgs(ComponentName(c,NetworkGrantService::class.java))
            .processNameSuffix("network_grant").version(NetworkGrantService.PROTOCOL_VERSION).daemon(false)
        val pending=CompletableDeferred<IBinder>()
        val connection=object:ServiceConnection{
            override fun onServiceConnected(name:ComponentName,service:IBinder){pending.complete(service)}
            override fun onServiceDisconnected(name:ComponentName){pending.completeExceptionally(IllegalStateException("Audit service disconnected"))}
        }
        return try{
            Shizuku.bindUserService(args,connection)
            val binder=withTimeoutOrNull(8000){pending.await()}?:return RoutingAuditEvidence.unavailable(AuditReason.BIND_TIMEOUT,expected.size)
            withContext(Dispatchers.IO){
                val data=Parcel.obtain();val reply=Parcel.obtain()
                try{
                    data.writeInterfaceToken(NetworkGrantService.DESCRIPTOR)
                    data.writeIntArray(expected.sorted().toIntArray());data.writeInt(mobileId)
                    if(!binder.transact(NetworkGrantService.AUDIT,data,reply,0))return@withContext RoutingAuditEvidence.unavailable(AuditReason.TRANSACTION_UNSUPPORTED,expected.size)
                    reply.readException()
                    val result=RoutingAuditResult.entries.getOrNull(reply.readInt())?:RoutingAuditResult.UNAVAILABLE
                    RoutingAuditEvidence.fromWire(result,if(reply.dataAvail()>0)reply.readString() else null)
                }finally{data.recycle();reply.recycle()}
            }
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:SecurityException){RoutingAuditEvidence.unavailable(AuditReason.SHELL_UNAUTHORIZED,expected.size)}
        catch(e:Exception){RoutingAuditEvidence.unavailable(AuditReason.BINDER_ERROR,expected.size)}
        finally{runCatching{Shizuku.unbindUserService(args,connection,true)}}
    }
}
