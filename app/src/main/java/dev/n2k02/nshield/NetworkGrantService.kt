package dev.n2k02.nshield

import android.os.Binder
import android.os.Parcel
import android.os.Process
import java.util.concurrent.TimeUnit
import java.io.ByteArrayOutputStream

/** Fixed NShield grant and read-only framework audit. No caller-supplied shell commands. */
class NetworkGrantService : Binder() {
    init { attachInterface(null, DESCRIPTOR) }
    override fun onTransact(code:Int,data:Parcel,reply:Parcel?,flags:Int):Boolean {
        if(code==DESTROY) {
            data.enforceInterface(DESCRIPTOR)
            check(Process.myUid()==2000 && Binder.getCallingUid()==2000)
            Process.killProcess(Process.myPid());return true
        }
        if(code!=GRANT&&code!=AUDIT)return super.onTransact(code,data,reply,flags)
        data.enforceInterface(DESCRIPTOR)
        // Never accept a caller-provided identity. Fail closed before processing any request.
        val caller=Binder.getCallingUid()
        if(Process.myUid()!=2000||caller !in 10000..19999)throw SecurityException("Invalid service identity or caller")
        val identity=Binder.clearCallingIdentity()
        val lookup=try{boundedCommand(listOf("/system/bin/pm","list","packages","--user","0","--uid",caller.toString()),4096)}finally{Binder.restoreCallingIdentity(identity)}
        if(lookup.output==null)throw SecurityException("Caller package lookup unavailable")
        if(!AuditCallerPolicy.matches(lookup.output,caller))throw SecurityException("Caller package not authorized")
        if(code==AUDIT){
            val start=data.dataPosition()
            check(data.dataAvail() in 8..16400)
            val count=data.readInt()
            check(count in 1..4096&&data.dataAvail()==count*4+4)
            data.setDataPosition(start)
            val expected=data.createIntArray()?.takeIf{it.all{n->n>=0}}?.toSet()?:emptySet()
            val mobileId=data.readInt()
            val token=Binder.clearCallingIdentity()
            val capture=try{boundedCommand(listOf("/system/bin/dumpsys","-t","5","connectivity","--short"),262144,true)}finally{Binder.restoreCallingIdentity(token)}
            val evidence=capture.output?.let{RoutingAuditParser.inspect(it,expected,mobileId)}
                ?:RoutingAuditEvidence.unavailable(capture.failure?:AuditReason.DUMP_READ_FAILED,expected.size)
            reply?.writeNoException();reply?.writeInt(evidence.result.ordinal);reply?.writeString(evidence.detail());return true
        }
        val process=ProcessBuilder("/system/bin/pm","grant","--user","0",
            "dev.n2k02.nshield","android.permission.WRITE_SECURE_SETTINGS").redirectErrorStream(true).start()
        process.outputStream.close()
        // Drain without storing shell output; the app independently checks permission readback.
        val drain=Thread{runCatching{process.inputStream.use{input->val b=ByteArray(1024);while(input.read(b)>=0){}}}}.apply{isDaemon=true;start()}
        val ok=try{process.waitFor(5,TimeUnit.SECONDS)&&process.exitValue()==0}finally{process.destroyForcibly();drain.interrupt()}
        reply?.writeNoException();reply?.writeInt(if(ok)1 else 0);return true
    }
    private data class Capture(val output:String?=null,val failure:AuditReason?=null)

    private fun boundedCommand(command:List<String>,limit:Int,preferencePrefix:Boolean=false):Capture {
        val p=try{ProcessBuilder(command).redirectErrorStream(true).start()}
            catch(_:SecurityException){return Capture(failure=AuditReason.DUMP_DENIED)}
            catch(_:Exception){return Capture(failure=AuditReason.DUMP_START_FAILED)}
        val output=ByteArrayOutputStream(minOf(limit,4096))
        val truncated=java.util.concurrent.atomic.AtomicBoolean(false)
        val readFailed=java.util.concurrent.atomic.AtomicBoolean(false)
        val reader=Thread{
            try{p.inputStream.use{input->
                val buffer=ByteArray(4096)
                while(true){
                    val n=input.read(buffer);if(n<0)break
                    val keep=minOf(n,limit-output.size())
                    if(keep>0)output.write(buffer,0,keep)
                    if(keep<n)truncated.set(true)
                }
            }}catch(_:Exception){readFailed.set(true)}
        }.apply{isDaemon=true}
        try{
            p.outputStream.close()
            reader.start()
            if(!p.waitFor(if(preferencePrefix)7 else 4,TimeUnit.SECONDS))return Capture(failure=AuditReason.DUMP_TIMEOUT)
            reader.join(500)
            if(reader.isAlive||readFailed.get())return Capture(failure=AuditReason.DUMP_READ_FAILED)
            val captured=output.toString("UTF-8")
            if(p.exitValue()!=0){
                val denied=captured.lineSequence().any{it.trim().startsWith("Permission Denial",true)||it.trim().startsWith("SecurityException",true)}
                return Capture(failure=if(denied)AuditReason.DUMP_DENIED else AuditReason.DUMP_EXIT_FAILED)
            }
            // A complete prefix is sufficient, but neither a timed-out or failed
            // process nor a missing section is interpreted as success.
            if(truncated.get()&&(!preferencePrefix||!RoutingAuditParser.hasCompleteSection(captured)))
                return Capture(failure=AuditReason.DUMP_TRUNCATED)
            return Capture(output=captured)
        }catch(_:Exception){return Capture(failure=AuditReason.DUMP_READ_FAILED)}
        finally{p.destroyForcibly();reader.interrupt()}
    }
    companion object {
        const val PROTOCOL_VERSION=6
        const val DESCRIPTOR="dev.n2k02.nshield.NetworkGrantService"
        const val GRANT=FIRST_CALL_TRANSACTION+1
        const val AUDIT=FIRST_CALL_TRANSACTION+2
        const val DESTROY=16777115
    }
}
