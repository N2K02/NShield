package dev.n2k02.nshield

import org.junit.Assert.*
import org.junit.Test

class CalibrationEfficiencyTest {
    @Test fun sharedWindowRatesDoNotOverstateCombinedGoodput(){
        val w=TransferReading(3_000_000,600,100,700)
        val m=TransferReading(1_000_000,900,100,1000)
        val p=ParallelReading(w,m,1000)
        assertEquals(24000,p.wifiContributionKbps)
        assertEquals(8000,p.mobileContributionKbps)
        assertEquals(32000,p.combinedKbps)
        assertTrue(w.kbps+m.kbps>p.combinedKbps)
        assertTrue(p.wifiContributionKbps+p.mobileContributionKbps<=p.combinedKbps)
    }
    @Test fun detectsSlowerParallelMeasurement(){
        val w=TransferReading(2_097_152,377)
        val m=TransferReading(2_097_152,1410)
        val c=LinkCalibration(1,2,100,w,m,ParallelReading(
            TransferReading(3_200_000,660),TransferReading(994_304,954),869))
        assertTrue(c.parallelGainPercent<0)
    }
    @Test fun calibrationRequiresMeaningfulMovableDemand(){
        val demand=mapOf(10001 to 2_000_000L,10002 to 1_000_000L,10003 to 0L)
        assertTrue(AutoCalibrationBudget.hasCandidate(demand,setOf(10001)))
        assertFalse(AutoCalibrationBudget.hasCandidate(demand,setOf(10001,10002)))
        assertFalse(AutoCalibrationBudget.hasCandidate(mapOf(10001 to 5_000_000L),emptySet()))
        assertFalse(AutoCalibrationBudget.hasCandidate(mapOf(10001 to 100L,10002 to 100L),emptySet()))
    }
}
