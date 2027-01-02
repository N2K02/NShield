package dev.n2k02.nshield

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import java.io.File
import kotlinx.coroutines.delay

internal enum class CalibrationLoadBlocker(val detail:String){
    NONE("Resource checks passed"),
    CPU_PRESSURE("CPU stall pressure is high"),
    MEMORY_PRESSURE("Memory stall pressure is high"),
    LOW_MEMORY("Available memory is low"),
    MEMORY_UNKNOWN("Memory state could not be verified"),
    SCHEDULER_BUSY("Device scheduling delay is high")
}

/** Pure decision logic. PSI is a stall percentage, not CPU utilization. */
internal object CalibrationLoadPolicy{
    const val CPU_LIMIT=20.0
    const val MEMORY_PSI_LIMIT=10.0
    const val MIN_MEMORY_FRACTION=0.08
    const val SCHEDULER_LAG_LIMIT_MS=100L
    fun psiAvg10(line:String?):Double?{
        val fields=line?.trim()?.split(Regex("\\s+"))?:return null
        if(fields.firstOrNull()!="some")return null
        return fields.firstOrNull{it.startsWith("avg10=")}?.substringAfter('=')?.toDoubleOrNull()
            ?.takeIf{it.isFinite()&&it in 0.0..100.0}
    }
    fun evaluate(cpuPsi:Double?,memoryPsi:Double?,lowMemory:Boolean?,available:Long?,total:Long?,
                 threshold:Long?,schedulerLagMs:Long?):CalibrationLoadBlocker{
        if(lowMemory==null||available==null||total==null||available<0||total<=0||available>total)
            return CalibrationLoadBlocker.MEMORY_UNKNOWN
        if(lowMemory||(threshold!=null&&threshold>0&&available<=threshold)||
            available.toDouble()/total<=MIN_MEMORY_FRACTION)return CalibrationLoadBlocker.LOW_MEMORY
        if(memoryPsi!=null&&memoryPsi.isFinite()&&memoryPsi in MEMORY_PSI_LIMIT..100.0)
            return CalibrationLoadBlocker.MEMORY_PRESSURE
        if(cpuPsi!=null&&cpuPsi.isFinite()&&cpuPsi in CPU_LIMIT..100.0)
            return CalibrationLoadBlocker.CPU_PRESSURE
        if(schedulerLagMs!=null&&schedulerLagMs>=SCHEDULER_LAG_LIMIT_MS)return CalibrationLoadBlocker.SCHEDULER_BUSY
        return CalibrationLoadBlocker.NONE
    }
}

/** Lives only for one optional calibration. No extra worker, periodic daemon,
 * privileged shell or device policy write. Concurrent readers share a cached
 * load decision so two transfers cannot multiply system calls. */
internal class CalibrationLoadGuard(context:Context){
    private val am=context.applicationContext.getSystemService(ActivityManager::class.java)
    private var sampledAt:Long?=null
    private var cached=CalibrationLoadBlocker.MEMORY_UNKNOWN
    private var lag:Long?=null
    private var lastLogged:String?=null
    private fun psi(kind:String):Double?=runCatching{
        File("/proc/pressure/"+kind).bufferedReader().use{CalibrationLoadPolicy.psiAvg10(it.readLine())}
    }.getOrNull()
    suspend fun prepare(){
        if(psi("cpu")==null){
            var worst=0L
            repeat(2){
                val start=SystemClock.elapsedRealtime()
                delay(200)
                worst=maxOf(worst,(SystemClock.elapsedRealtime()-start-200).coerceAtLeast(0))
            }
            lag=worst
        }
    }
    @Synchronized fun check():CalibrationLoadBlocker{
        val now=SystemClock.elapsedRealtime()
        val previous=sampledAt
        if(previous!=null&&now>=previous&&now-previous<2000)return cached
        val cpu=psi("cpu");val memory=psi("memory")
        val info=runCatching{
            val manager=am?:return@runCatching null
            ActivityManager.MemoryInfo().also{manager.getMemoryInfo(it)}
        }.getOrNull()
        cached=CalibrationLoadPolicy.evaluate(cpu,memory,info?.lowMemory,info?.availMem,info?.totalMem,info?.threshold,lag)
        sampledAt=now
        val message="Calibration load: cpuPsi="+(cpu?.toString()?:"unavailable")+
            " memoryPsi="+(memory?.toString()?:"unavailable")+" schedulerLagMs="+(lag?.toString()?:"not sampled")+
            " decision="+cached.name
        // Log once per decision/source change, not every transfer chunk.
        val key=cached.name+":"+(cpu!=null)+":"+(memory!=null)
        if(lastLogged!=key){lastLogged=key;ShieldState.log(message)}
        return cached
    }
}
