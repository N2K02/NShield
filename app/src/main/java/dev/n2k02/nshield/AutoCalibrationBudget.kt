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

// A small session-local guard for optional probe traffic, not a bandwidth cap.
// Three consecutive high-load seconds, fresh within five seconds, postpone
// only synthetic transfers. Normal routing and safe allocation are unchanged.
internal class CalibrationTrafficGuard{
    private var streakMs=0L
    private var lastAt:Long?=null
    fun reset(){streakMs=0;lastAt=null}
    fun observe(now:Long,paired:PairedTraffic?){
        val previous=lastAt
        if(now<0||paired==null||paired.elapsedMs !in 500L..5000L||
            paired.wifi.rx<0||paired.wifi.tx<0||paired.mobile.rx<0||paired.mobile.tx<0){reset();return}
        if(previous!=null&&(now<=previous||now-previous>5000))reset()
        lastAt=now
        streakMs=if(paired.downMbps>=20.0||paired.upMbps>=3.0)
            (streakMs+paired.elapsedMs).coerceAtMost(5000L) else 0L
    }
    fun busy(now:Long):Boolean=lastAt?.let{now>=it&&now-it<=5000&&streakMs>=3000}==true
}
