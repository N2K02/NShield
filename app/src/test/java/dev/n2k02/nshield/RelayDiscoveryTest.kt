package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class RelayDiscoveryTest{
    @Test fun nameIsStableAndDifferentForDifferentTrustRoots(){
        val first=RelayDiscovery.serviceName(byteArrayOf(1,2,3))
        assertEquals(first,RelayDiscovery.serviceName(byteArrayOf(1,2,3)))
        assertNotEquals(first,RelayDiscovery.serviceName(byteArrayOf(1,2,4)))
        assertTrue(first.matches(Regex("nshield-[0-9a-f]{32}")))
    }
    @Test fun addressHintsAreNumericAndUsable(){
        assertEquals("192.168.1.20",RelayDiscovery.numericAddress("192.168.1.20")?.hostAddress)
        for(bad in listOf("localhost","127.0.0.1","0.0.0.0","224.1.1.1","192.168.01.1","192.168.1.256","10.77.0.2"))assertNull(RelayDiscovery.numericAddress(bad))
    }
}
