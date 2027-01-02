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
    private class AuditServiceDisconnected:IllegalStateException()
    suspend fun inspect(c:Context,expected:Set<Int>,mobileId:Int):RoutingAuditEvidence {
        if(expected.isEmpty()||expected.size>4096||mobileId<=0)return RoutingAuditEvidence.unavailable(AuditReason.INVALID_INPUT,expected.size)
        if(!PrivilegeAudit.authorized())return RoutingAuditEvidence.unavailable(AuditReason.SHELL_UNAUTHORIZED,expected.size)
        // The fixed shell service reports its actual DUMP result; a remote precheck can be inconclusive.
        val args=Shizuku.UserServiceArgs(ComponentName(c,NetworkGrantService::class.java))
            .processNameSuffix("network_grant").version(NetworkGrantService.PROTOCOL_VERSION).daemon(false)
        val pending=CompletableDeferred<IBinder>()
        var stage=AuditReason.BIND_FAILED
        val connection=object:ServiceConnection{
            override fun onServiceConnected(name:ComponentName,service:IBinder){pending.complete(service)}
            override fun onServiceDisconnected(name:ComponentName){pending.completeExceptionally(AuditServiceDisconnected())}
        }
        return try{
            Shizuku.bindUserService(args,connection)
            val binder=withTimeoutOrNull(8000){pending.await()}?:return RoutingAuditEvidence.unavailable(AuditReason.BIND_TIMEOUT,expected.size)
            stage=AuditReason.TRANSACT_FAILED
            if(!binder.pingBinder())return RoutingAuditEvidence.unavailable(AuditReason.SERVICE_DEAD,expected.size)
            withContext(Dispatchers.IO){
                val data=Parcel.obtain();val reply=Parcel.obtain()
                try{
                    data.writeInterfaceToken(NetworkGrantService.DESCRIPTOR)
                    data.writeIntArray(expected.sorted().toIntArray());data.writeInt(mobileId)
                    if(!binder.transact(NetworkGrantService.AUDIT,data,reply,0))return@withContext RoutingAuditEvidence.unavailable(AuditReason.TRANSACTION_UNSUPPORTED,expected.size)
                    stage=AuditReason.REPLY_INVALID
                    reply.readException()
                    val result=RoutingAuditResult.entries.getOrNull(reply.readInt())?:return@withContext RoutingAuditEvidence.unavailable(AuditReason.REPLY_INVALID,expected.size)
                    val decoded=RoutingAuditEvidence.fromWire(result,if(reply.dataAvail()>0)reply.readString() else null)
                    if(decoded.expectedCount!=expected.size&&decoded.reason!=AuditReason.LEGACY_DETAIL)RoutingAuditEvidence.unavailable(AuditReason.REPLY_INVALID,expected.size) else decoded
                }finally{data.recycle();reply.recycle()}
            }
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:AuditServiceDisconnected){RoutingAuditEvidence.unavailable(AuditReason.SERVICE_DISCONNECTED,expected.size)}
        catch(e:android.os.DeadObjectException){RoutingAuditEvidence.unavailable(AuditReason.SERVICE_DEAD,expected.size)}
        catch(e:SecurityException){
            val reason=when(e.message){
                "Invalid service identity or caller"->AuditReason.SERVICE_IDENTITY_INVALID
                "Caller package lookup unavailable"->AuditReason.CALLER_LOOKUP_FAILED
                "Caller package not authorized"->AuditReason.CALLER_NOT_ALLOWED
                else->AuditReason.SHELL_UNAUTHORIZED
            }
            RoutingAuditEvidence.unavailable(reason,expected.size)
        }
        catch(e:Exception){RoutingAuditEvidence.unavailable(stage,expected.size)}
        finally{runCatching{Shizuku.unbindUserService(args,connection,true)}}
    }
}
