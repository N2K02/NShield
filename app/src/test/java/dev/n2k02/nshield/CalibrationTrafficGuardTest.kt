package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class CalibrationTrafficGuardTest{
    private fun sample(rx:Long=3_000_000,tx:Long=0)=PairedTraffic(1000,TrafficDelta(rx,tx),TrafficDelta(0,0))
    @Test fun sustainedExistingTrafficDefersOnlyFreshProbes(){
        val guard=CalibrationTrafficGuard()
        guard.observe(1000,sample());guard.observe(2000,sample())
        assertFalse(guard.busy(2000))
        guard.observe(3000,sample())
        assertTrue(guard.busy(3000))
        assertFalse(guard.busy(8001))
        guard.observe(4000,sample(0,0))
        assertFalse(guard.busy(4000))
    }
    @Test fun invalidAndNetworkResetDoNotCarryTrafficForward(){
        val guard=CalibrationTrafficGuard()
        for(i in 1L..3L)guard.observe(i*1000,sample(0,400_000))
        assertTrue(guard.busy(3000))
        guard.observe(4000,null)
        assertFalse(guard.busy(4000))
        guard.observe(5000,sample())
        guard.reset()
        assertFalse(guard.busy(5000))
    }
}
