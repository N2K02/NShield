package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class LinkActivityWindowTest{
 @Test fun smallSamplesAccumulate(){
    val m=LinkActivityMeter();m.sample(0,0,0)
    for(i in 1..3)assertFalse(m.sample(i*9000L,i*9000L,i*1000L).bothObserved)
    assertTrue(m.sample(36000,36000,4000).bothObserved)
    assertFalse(m.sample(36000,36000,15000).bothObserved)
 }
}
