package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class AdaptiveCapacityTest{
 @Test fun healthyWifiGetsPreference(){assertEquals(AdaptiveCapacity.Estimate(300,100),AdaptiveCapacity.estimate(100,100,50,50))}
 @Test fun slowerWifiCanUseMobile(){assertEquals(AdaptiveCapacity.Estimate(100,200),AdaptiveCapacity.estimate(100,200,300,100))}
 @Test fun unknownUsesWifiFirst(){assertEquals(AdaptiveCapacity.Estimate(3000,1000),AdaptiveCapacity.estimate(0,100,null,null))}
 @Test fun extremeWeightsSafe(){val e=AdaptiveCapacity.estimate(Int.MAX_VALUE,Int.MAX_VALUE,1,1);assertTrue(e.wifi>e.mobile);assertTrue(e.mobile>0)}
}
