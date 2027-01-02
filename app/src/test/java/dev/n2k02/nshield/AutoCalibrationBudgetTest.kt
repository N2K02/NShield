package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class AutoCalibrationBudgetTest{
    @Test fun cooldownAndBudgetSurviveRestarts(){
        val now=100000000L
        val first=AutoCalibrationBudget.reserve(now,0,0,0)!!
        assertEquals(1,first.count)
        assertNull(AutoCalibrationBudget.reserve(now+1,first.start,1,now))
        assertEquals(2,AutoCalibrationBudget.reserve(now+AutoCalibrationBudget.COOLDOWN,first.start,1,now)!!.count)
        assertNull(AutoCalibrationBudget.reserve(now+AutoCalibrationBudget.COOLDOWN,first.start,4,now))
        assertEquals(1,AutoCalibrationBudget.reserve(now+AutoCalibrationBudget.WINDOW,first.start,4,now)!!.count)
        assertNull(AutoCalibrationBudget.reserve(now-1,first.start,1,now))
    }
    @Test fun onlyVerifiedInteractiveDemandCanRequestProbe(){
        assertTrue(AutoCalibrationBudget.needsCalibration(100,100,true,true,true))
        assertFalse(AutoCalibrationBudget.needsCalibration(99,100,true,true,true))
        assertFalse(AutoCalibrationBudget.needsCalibration(100,100,false,true,true))
        assertFalse(AutoCalibrationBudget.needsCalibration(100,100,true,false,true))
        assertFalse(AutoCalibrationBudget.needsCalibration(100,100,true,true,false))
    }
    @Test fun uploadEvidenceRequiresBothCompleteAcknowledgedTransfers(){
        val d=TransferReading(ParallelLinkProbe.PAYLOAD,1000)
        val u=TransferReading(ParallelLinkProbe.UPLOAD_PAYLOAD,1000)
        val c=LinkCalibration(1,2,100,d,d,ParallelReading(d,d,1000))
        assertNull(c.uploadRates())
        assertNull(c.copy(wifiUpload=u).uploadRates())
        assertNull(c.copy(wifiUpload=u,mobileUpload=u.copy(bytes=1)).uploadRates())
        assertArrayEquals(intArrayOf(u.kbps,u.kbps),c.copy(wifiUpload=u,mobileUpload=u).uploadRates())
    }
}
