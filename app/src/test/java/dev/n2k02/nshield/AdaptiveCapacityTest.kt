package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class AdaptiveCapacityTest{
 @Test fun equalCapacityNotBiased(){assertEquals(AdaptiveCapacity.Estimate(100,100),AdaptiveCapacity.estimate(100,100,50,50))}
 @Test fun preservesActualCapacityRatio(){assertEquals(AdaptiveCapacity.Estimate(100000,20500),AdaptiveCapacity.estimate(100000,20500,50,50))}
 @Test fun latencyDoesNotInventBandwidth(){assertEquals(AdaptiveCapacity.Estimate(100,200),AdaptiveCapacity.estimate(100,200,300,100))}
 @Test fun unknownOnlyUsesFallback(){assertEquals(AdaptiveCapacity.Estimate(100,100),AdaptiveCapacity.estimate(0,100,null,null));assertEquals(AdaptiveCapacity.Estimate(300,100),AdaptiveCapacity.estimate(300,0,null,null))}
 @Test fun extremeWeightsSafe(){assertEquals(AdaptiveCapacity.Estimate(Int.MAX_VALUE,Int.MAX_VALUE),AdaptiveCapacity.estimate(Int.MAX_VALUE,Int.MAX_VALUE,1,1))}
}
