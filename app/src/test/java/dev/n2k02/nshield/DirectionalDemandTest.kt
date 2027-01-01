package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class DirectionalDemandTest{
 @Test fun totalsIncludeBothDirectionsAndSaturate(){
    val d=DirectionalDemand(mapOf(10001 to Long.MAX_VALUE,10002 to 20L),mapOf(10001 to 10L,10003 to 30L))
    assertEquals(mapOf(10001 to Long.MAX_VALUE,10002 to 20L,10003 to 30L),d.totals())
 }
 @Test fun negativeInputDoesNotInventDemand(){
    assertEquals(mapOf(10001 to 0L),DirectionalDemand(mapOf(10001 to -1L),mapOf(10001 to -2L)).totals())
 }
}
