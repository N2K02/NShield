package dev.n2k02.nshield
import android.content.Context
/** Host contract for future verified automatic updater integration. Active route quiescence
 * cannot be proven with Android's delayed accounting, so refuse it rather than interrupt calls.
 * A pending ON intent is not cleared when an idle lease is acquired or released.
 */
internal object NShieldUpdateAdmission{
    private fun restored(c:Context)=ShieldState.status.value=="Stopped"&&!ShieldState.nativeActive.value&&!SystemRouting(c).pending
    private fun protectedIdle(c:Context):Boolean{
        if(!AdaptiveLivePolicy.communicationClear(c))return false
        val apps=AppCatalog.candidates(c,emptySet())
        val foreground=UsageDemand.recentlyForeground(c,apps,System.currentTimeMillis())?:return false
        return foreground.isEmpty()
    }
    fun tryAcquire(c:Context):RunAdmission.Lease?=ShieldRun.admission.tryLease(restored(c),protectedIdle(c))
    fun stillIdle(c:Context,lease:RunAdmission.Lease):Boolean=lease.stillIdle(restored(c),protectedIdle(c))
}
