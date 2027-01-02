package dev.n2k02.nshield

import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.n2k02.updater.UpdateAutoInstallGuard
import dev.n2k02.updater.UpdateAutoInstallLease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/** Keep automatic installation inside the same operation admission as the routing service.
 * Android has no verified per-UID socket-idle signal, so active routing is never stopped
 * to obtain a lease. A durable ON intent may wait while stopped/restored, then resume safely.
 */
internal object NShieldUpdateAdmission{
    private fun restored(c:Context)=ShieldState.status.value=="Stopped"&&!ShieldState.nativeActive.value&&!SystemRouting(c).pending
    private fun protectedIdle(c:Context):Boolean=runCatching{
        if(!AdaptiveLivePolicy.communicationClear(c))return false
        val apps=AppCatalog.candidates(c,emptySet())
        // Unknown, denied or incomplete accounting is not idle evidence.
        val foreground=UsageDemand.recentlyForeground(c,apps,System.currentTimeMillis())?:return false
        foreground.isEmpty()
    }.getOrDefault(false)
    @JvmStatic fun preflight(c:Context):Boolean=ShieldRun.admission.availableForInstall()&&restored(c)&&protectedIdle(c)
    private fun acquireAfterProof(c:Context,proof:Boolean)=ShieldRun.admission.tryLease(restored(c),proof)
    @JvmStatic fun tryAcquire(c:Context):RunAdmission.Lease?=acquireAfterProof(c,protectedIdle(c))
    @JvmStatic fun stillIdle(c:Context,lease:RunAdmission.Lease):Boolean=lease.stillIdle(restored(c),protectedIdle(c))

    fun guard(context:Context):UpdateAutoInstallGuard{
        val app=context.applicationContext
        return object:UpdateAutoInstallGuard{
            override suspend fun isIdleForAutomaticUpdate()=withContext(Dispatchers.IO){preflight(app)}
            override suspend fun tryAcquireInstallLease():UpdateAutoInstallLease? {
                // Suspend only before acquiring. Cancellation while returning from
                // withContext must never strand an already-acquired reservation.
                val proof=withContext(Dispatchers.IO){protectedIdle(app)}
                val reservation=acquireAfterProof(app,proof)?:return null
                // No route write: the lease rejects all queued/sticky start admission.
                return object:UpdateAutoInstallLease{
                    private val closed=AtomicBoolean(false)
                    override suspend fun isStillIdle()=withContext(Dispatchers.IO){!closed.get()&&stillIdle(app,reservation)}
                    override fun close(){
                        if(!closed.compareAndSet(false,true))return
                        reservation.close()
                        // If install fails/abandoned, or commit returns before replacement,
                        // retain desired ON and retry only via Android-permitted lifecycle.
                        Handler(Looper.getMainLooper()).post{if(ShieldRun.enabled.value)ShieldRun.request(app)}
                    }
                }
            }
        }
    }
}
