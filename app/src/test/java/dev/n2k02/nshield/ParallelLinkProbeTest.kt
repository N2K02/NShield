package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class ParallelLinkProbeTest{
 private val r=TransferReading(2L*1024*1024,1000)
 private val half=r.copy(bytes=1024L*1024)
 private val c=LinkCalibration(1,2,1000,r,r,ParallelReading(half,half,1000))
 @Test fun parallelMakespan(){assertEquals(16777,r.kbps);assertEquals(16777,c.parallel.combinedKbps);assertEquals(0,TransferReading(10,0).kbps)}
 @Test fun rejectsNonOverlappingTransfers(){
    val disjoint=ParallelReading(r.copy(readStartMs=100,readEndMs=200),r.copy(readStartMs=200,readEndMs=400),400)
    assertEquals(0L,disjoint.overlapMs)
    assertFalse(c.copy(parallel=disjoint).usable(1,2,2000))
    assertEquals(50L,ParallelReading(r.copy(readStartMs=100,readEndMs=250),r.copy(readStartMs=200,readEndMs=400),400).overlapMs)
 }
 @Test fun weightedParallelPayload(){
    val weighted=ParallelReading(r.copy(bytes=1536L*1024),r.copy(bytes=512L*1024),1000)
    assertTrue(c.copy(parallel=weighted).usable(1,2,2000))
    assertFalse(c.copy(parallel=weighted.copy(mobile=r.copy(bytes=1))).usable(1,2,2000))
 }
 @Test fun freshMatchingNetworks(){assertTrue(c.usable(1,2,2000));assertFalse(c.usable(1,3,2000));assertFalse(c.usable(1,2,1000+16*60_000));assertFalse(c.usable(1,2,999));assertFalse(c.copy(mobileSolo=TransferReading(1,1000)).usable(1,2,2000))}
}
