package dev.n2k02.nshield

import android.os.Binder
import android.os.Parcel
import android.os.Process
import java.util.concurrent.TimeUnit

/** Only grants NShield's declared development permission, no caller-supplied shell commands. */
class NetworkGrantService : Binder() {
    init { attachInterface(null, DESCRIPTOR) }
    override fun onTransact(code:Int,data:Parcel,reply:Parcel?,flags:Int):Boolean {
        if(code==DESTROY) {
            data.enforceInterface(DESCRIPTOR)
            check(Process.myUid()==2000 && Binder.getCallingUid()==2000)
            Process.killProcess(Process.myPid());return true
        }
        if(code!=GRANT)return super.onTransact(code,data,reply,flags)
        data.enforceInterface(DESCRIPTOR)
        check(Process.myUid()==2000)
        val caller=Binder.getCallingUid()
        check(caller in 10000..19999) // Primary-user application only.
        val process=ProcessBuilder("/system/bin/pm","grant","--user","0",
            "dev.n2k02.nshield","android.permission.WRITE_SECURE_SETTINGS").redirectErrorStream(true).start()
        process.outputStream.close()
        // Drain without storing shell output; the app independently checks permission readback.
        val drain=Thread{runCatching{process.inputStream.use{input->val b=ByteArray(1024);while(input.read(b)>=0){}}}}.apply{isDaemon=true;start()}
        val ok=try{process.waitFor(5,TimeUnit.SECONDS)&&process.exitValue()==0}finally{process.destroyForcibly();drain.interrupt()}
        reply?.writeNoException();reply?.writeInt(if(ok)1 else 0);return true
    }
    companion object {
        const val DESCRIPTOR="dev.n2k02.nshield.NetworkGrantService"
        const val GRANT=FIRST_CALL_TRANSACTION+1
        const val DESTROY=16777115
    }
}
