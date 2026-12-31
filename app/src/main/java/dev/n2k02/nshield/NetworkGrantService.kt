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
        check(Process.myUid()==2000)
        val caller=Binder.getCallingUid()
        check(caller in 10000..19999)
        // Resolve the actual binder caller, never trust an app-provided package name.
        val packages=boundedCommand(listOf("/system/bin/pm","list","packages","--uid",caller.toString()),4096)
        check(packages?.lineSequence()?.map{it.trim()}?.filter{it.startsWith("package:")}?.toSet()==setOf("package:dev.n2k02.nshield"))
        if(code==AUDIT){
            val start=data.dataPosition()
            check(data.dataAvail() in 8..16400)
            val count=data.readInt()
            check(count in 1..4096&&data.dataAvail()==count*4+4)
            data.setDataPosition(start)
            val expected=data.createIntArray()?.takeIf{it.all{n->n>=0}}?.toSet()?:emptySet()
            val mobileId=data.readInt()
            val dump=boundedCommand(listOf("/system/bin/dumpsys","-t","5","connectivity","--short"),262144,true)
            val result=dump?.let{RoutingAuditParser.parse(it,expected,mobileId)}?:RoutingAuditResult.UNAVAILABLE
            val detail=when{dump==null->"framework dump failed or incomplete";dump.contains("Permission Denial",true)->"framework DUMP permission denied";!dump.contains("Current network preferences:")->"preferences section absent";!dump.contains("Current Networks:")->"incomplete preference section";!dump.contains("Mobile data preferred UIDs:")->"UID preference section absent";result==RoutingAuditResult.UNAVAILABLE->"unrecognized route format";else->"framework preference section parsed"}
            reply?.writeNoException();reply?.writeInt(result.ordinal);reply?.writeString(detail);return true
        }
        val process=ProcessBuilder("/system/bin/pm","grant","--user","0",
            "dev.n2k02.nshield","android.permission.WRITE_SECURE_SETTINGS").redirectErrorStream(true).start()
        process.outputStream.close()
        // Drain without storing shell output; the app independently checks permission readback.
        val drain=Thread{runCatching{process.inputStream.use{input->val b=ByteArray(1024);while(input.read(b)>=0){}}}}.apply{isDaemon=true;start()}
        val ok=try{process.waitFor(5,TimeUnit.SECONDS)&&process.exitValue()==0}finally{process.destroyForcibly();drain.interrupt()}
        reply?.writeNoException();reply?.writeInt(if(ok)1 else 0);return true
    }
    private fun boundedCommand(command:List<String>,limit:Int,preferencePrefix:Boolean=false):String?=runCatching{
        val p=ProcessBuilder(command).redirectErrorStream(true).start()
        p.outputStream.close()
        val output=ByteArrayOutputStream(minOf(limit,4096))
        val truncated=java.util.concurrent.atomic.AtomicBoolean(false)
        val reader=Thread{
            runCatching{p.inputStream.use{input->
                val buffer=ByteArray(4096)
                while(true){
                    val n=input.read(buffer);if(n<0)break
                    val keep=minOf(n,limit-output.size())
                    if(keep>0)output.write(buffer,0,keep)
                    if(keep<n)truncated.set(true)
                }
            }}
        }.apply{isDaemon=true;start()}
        try{
            if(!p.waitFor(if(preferencePrefix)7 else 4,TimeUnit.SECONDS)||p.exitValue()!=0)return@runCatching null
            reader.join(500)
            if(reader.isAlive)null else {
                val captured=output.toString("UTF-8")
                // Only accept a truncated dump when the complete preference section precedes the boundary.
                if(truncated.get()&&(!preferencePrefix||!captured.contains("Current network preferences:")||!captured.contains("\nCurrent Networks:")))null else captured
            }
        }finally{p.destroyForcibly();reader.interrupt()}
    }.getOrNull()
    companion object {
        const val DESCRIPTOR="dev.n2k02.nshield.NetworkGrantService"
        const val GRANT=FIRST_CALL_TRANSACTION+1
        const val AUDIT=FIRST_CALL_TRANSACTION+2
        const val DESTROY=16777115
    }
}
