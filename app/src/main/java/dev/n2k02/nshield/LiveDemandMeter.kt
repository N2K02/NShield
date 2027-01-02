package dev.n2k02.nshield
import java.util.concurrent.atomic.AtomicLong
internal data class LiveDemand(val predicted:DirectionalDemand,val busy:Set<Int>,val epoch:Long,val observedAt:Long)
internal interface DemandBackend{
    fun reset(epoch:Long)
    fun sample(epoch:Long,now:Long,ids:IntArray,down:LongArray,up:LongArray):LongArray?
}
private object RustDemandBackend:DemandBackend{
    override fun reset(epoch:Long){if(NativeCore.available)try{NativeCore.resetDemand(epoch)}catch(_:LinkageError){}}
    override fun sample(epoch:Long,now:Long,ids:IntArray,down:LongArray,up:LongArray)=
        if(NativeCore.available)try{NativeCore.sampleDemand(epoch,now,ids,down,up)}catch(_:LinkageError){null}else null
}
internal class LiveDemandMeter(private val backend:DemandBackend=RustDemandBackend){
    private var identities:Map<Int,String>?=null
    var epoch:Long=generation.incrementAndGet()
        private set
    var status="Learning application demand"
        private set
    fun reset(){identities=null;epoch=generation.incrementAndGet();backend.reset(epoch);status="Learning application demand"}
    fun sample(snapshot:DirectionalDemand?,apps:Map<Int,String>,now:Long):LiveDemand?{
        if(snapshot==null||now<0||apps.size !in 2..10000||apps.keys.any{it !in 10000..19999}){
            reset();status="Waiting for Android traffic accounting";return null}
        if(identities!=apps){reset();identities=apps.toMap()}
        val ids=apps.keys.sorted().toIntArray()
        val down=LongArray(ids.size){snapshot.download[ids[it]]?:0L};val up=LongArray(ids.size){snapshot.upload[ids[it]]?:0L}
        if(down.any{it<0}||up.any{it<0}){reset();status="Invalid traffic accounting";return null}
        val out=backend.sample(epoch,now,ids,down,up)
        if(out==null){reset();status="Native demand evidence unavailable";return null}
        if(out.size==1){status=when(out[0]){1L->"Learning application demand";2L->"Invalid traffic accounting";3L->"Traffic accounting reset";4L->"Traffic evidence expired";5L->"Waiting for fresh traffic accounting";else->"Waiting for Android traffic accounting"};return null}
        val n=ids.size
        if(out.size!=3+3*n||out[0]!=0L||out[1]!=epoch||out[2]!=now||
            (3 until 3+2*n).any{out[it] !in 0L..(1L shl 40)}||(3+2*n until out.size).any{out[it] !in 0L..1L}){
            reset();status="Invalid native demand evidence";return null}
        status="Evaluating recent demand"
        return LiveDemand(DirectionalDemand(ids.indices.associate{ids[it] to out[3+it]},ids.indices.associate{ids[it] to out[3+n+it]}),
            ids.indices.filter{out[3+2*n+it]==1L}.map{ids[it]}.toSet(),epoch,now)
    }
    companion object{private val generation=AtomicLong()}
}
internal enum class LiveResult{UNCHANGED,APPLIED,UNSAFE}
internal object AllocationReasons{
    fun label(code:Int)=when(code){
        1->"Allocation cooldown";2->"Protected or active application";3->"Waiting for fresh demand"
        4->"Measured link capacity unavailable";5->"Measured latency evidence unavailable"
        6->"Device policy protects current allocation";7->"No safe candidate with meaningful benefit"
        8->"Material throughput headroom";9->"Material latency improvement";else->"Native allocation evidence unavailable"
    }
}
