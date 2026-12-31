package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class DnsProbeTest{
 @Test fun fixedQuestion(){
    val q=DnsProbe.question()
    assertEquals(29,q.size)
    assertEquals(1,q[5].toInt())
    assertEquals("example",String(q,13,7,Charsets.US_ASCII))
    assertEquals("com",String(q,21,3,Charsets.US_ASCII))
    assertEquals(1,q[26].toInt())
    assertEquals(1,q[28].toInt())
 }
}
