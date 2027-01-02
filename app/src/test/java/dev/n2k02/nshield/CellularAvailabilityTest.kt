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
 @Test fun activeTransportDeterminesSingleLinkAndRestoration(){
    assertEquals(SingleLink.MOBILE,singleLinkFor(CellularMode.READY,false,true,true,true))
    assertEquals(SingleLink.NONE,singleLinkFor(CellularMode.READY,true,false,true,true))
    assertEquals(SingleLink.WIFI,singleLinkFor(CellularMode.UNAVAILABLE,true,false,true,true))
    assertEquals(SingleLink.WIFI,singleLinkFor(CellularMode.NO_SIM,false,false,false,true))
    assertEquals(SingleLink.NONE,singleLinkFor(CellularMode.READY,false,true,false,true))
    assertEquals(SingleLink.NONE,singleLinkFor(CellularMode.READY,false,true,true,false))
    assertEquals(SingleLink.NONE,singleLinkFor(CellularMode.UNAVAILABLE,false,true,true,true))
    assertEquals(CellularStartPath.PASSIVE,cellularStartPath(CellularMode.READY,false,SingleLink.MOBILE))
    assertEquals(CellularStartPath.RESTORE_ONLY,cellularStartPath(CellularMode.READY,true,SingleLink.MOBILE))
    assertEquals(CellularStartPath.PASSIVE,cellularStartPath(CellularMode.UNAVAILABLE,false,SingleLink.WIFI))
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
