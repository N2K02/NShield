package dev.n2k02.nshield

/** Pure, fail-closed policy; attempts (including failures) are charged before
 * network I/O and survive process death. Wall-clock rollback blocks probes. */
internal object AutoCalibrationBudget{
    const val COOLDOWN=15*60_000L
    const val WINDOW=24*60*60_000L
    const val MAX_ATTEMPTS=4
    data class Reservation(val start:Long,val count:Int)
    fun reserve(now:Long,start:Long,count:Int,last:Long):Reservation?{
        if(now<=0||start<0||last<0||count !in 0..MAX_ATTEMPTS||now<start||now<last)return null
        if(last!=0L&&now-last<COOLDOWN)return null
        if(start==0L||now-start>=WINDOW)return Reservation(now,1)
        if(count>=MAX_ATTEMPTS)return null
        return Reservation(start,count+1)
    }
    /** Do not spend a data-budget attempt if all forecast demand is protected
     * or a single-app workload cannot benefit from per-UID allocation. */
    fun hasCandidate(totals:Map<Int,Long>,locked:Set<Int>):Boolean =
        totals.values.count{it>0}>=2&&totals.any{(uid,bytes)->bytes>0&&uid !in locked}&&
            totals.values.sumOf{it.coerceAtLeast(0).toDouble()}>=1_048_576.0
    fun needsCalibration(now:Long,nextMove:Long,interactive:Boolean,healthy:Boolean,audited:Boolean)=
        now>=nextMove&&interactive&&healthy&&audited
}
