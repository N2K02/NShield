package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class CellularAvailabilityTest{
 @Test fun hardwareAndNoSimOnlyHideMobileWhenProven(){
    assertEquals(CellularMode.NO_HARDWARE,CellularAvailability.fallback(0,false,-1,intArrayOf()))
    assertEquals(CellularMode.NO_SIM,CellularAvailability.fallback(1,false,1,intArrayOf(1,1)))
    for(v in listOf(intArrayOf(),intArrayOf(1,0),intArrayOf(0,0),intArrayOf(99),IntArray(5))){
        val mode=CellularAvailability.fallback(1,false,1,v);assertFalse(mode.wifiOnly);assertFalse(mode.dualEligible)
    }
 }
 @Test fun unavailableAndNoSimOnlyAdmitPassiveOrJournalRestoration(){
    for(mode in listOf(CellularMode.NO_SIM,CellularMode.NO_HARDWARE,CellularMode.UNKNOWN,CellularMode.UNAVAILABLE)){
        assertEquals(CellularStartPath.PASSIVE,cellularStartPath(mode,false))
        assertEquals(CellularStartPath.RESTORE_ONLY,cellularStartPath(mode,true))
    }
    assertEquals(CellularStartPath.DUAL,cellularStartPath(CellularMode.READY,false))
    assertEquals(CellularStartPath.DUAL,cellularStartPath(CellularMode.READY,true))
 }
 @Test fun parallelismRequiresEqualWindowGainAndVerifiedOverlap(){
    assertEquals(2,WifiParallelPolicy.fallback(1150,1000,500,true))
    assertEquals(1,WifiParallelPolicy.fallback(1149,1000,500,true))
    assertEquals(0,WifiParallelPolicy.fallback(1000,500,0,true))
    assertEquals(0,WifiParallelPolicy.fallback(1000,500,300,false))
    assertEquals(0,WifiParallelPolicy.fallback(Long.MAX_VALUE,1,1,true))
 }
 @Test fun multiSimAndActualCellularEvidenceRespectUserDataOff(){
    assertEquals(CellularMode.READY,CellularAvailability.fallback(1,false,1,intArrayOf(1,2)))
    assertEquals(CellularMode.READY,CellularAvailability.fallback(0,true,-1,intArrayOf()))
    assertEquals(CellularMode.UNAVAILABLE,CellularAvailability.fallback(1,true,0,intArrayOf(2)))
    assertEquals(CellularMode.UNAVAILABLE,CellularAvailability.fallback(1,false,0,intArrayOf(2)))
    assertEquals(CellularMode.UNAVAILABLE,CellularAvailability.fallback(1,false,1,intArrayOf(1,3)))
    assertEquals(CellularMode.UNKNOWN,CellularAvailability.fallback(1,false,-1,intArrayOf(2)))
 }
}
