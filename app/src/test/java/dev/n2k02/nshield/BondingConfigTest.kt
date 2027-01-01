package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
class BondingConfigTest {
    @Test fun validRelayAndAutomaticDefaults(){
        val c=BondingConfig.parse("Relay.Example.org","client")!!
        assertEquals("relay.example.org",c.host)
        assertEquals(8443,c.wifiPort);assertEquals(8444,c.mobilePort)
    }
    @Test fun rejectsInvalidIdentityAndAlias(){
        for(h in listOf("https://relay.example.org","*.example.org","127.0.0.1","a..org","-a.org","localhost"))assertNull(BondingConfig.parse(h,"client"))
        assertNull(BondingConfig.parse("relay.example.org"," "))
    }
    @Test fun numericRelayWithoutDomain(){
        assertEquals("192.0.2.5",BondingConfig.parse("192.0.2.5","client")?.host)
        assertNull(BondingConfig.parse("192.00.2.5","client"))
        assertNull(BondingConfig.parse("10.77.0.1","client"))
    }
    @Test fun filtersUnsafeResolvedAddresses(){
        for(ip in listOf("10.77.0.1","10.77.0.2","127.0.0.1","0.0.0.0","224.1.1.1","169.254.1.1","::1","::"))assertFalse(BondingConfig.usableAddress(InetAddress.getByName(ip)))
        assertTrue(BondingConfig.usableAddress(InetAddress.getByName("192.0.2.5")))
        assertTrue(BondingConfig.usableAddress(InetAddress.getByName("2001:db8::5")))
    }
    @Test fun boundedBackoff(){
        assertEquals(listOf(1000L,2000L,4000L,null), (0..3).map(BondingConfig::retryDelayMs))
        assertNull(BondingConfig.retryDelayMs(-1))
    }

    @Test fun reconnectBackoffIsBounded(){
        assertEquals(listOf(2000L,5000L,10000L,30000L,30000L),(0..4).map{BondingConfig.reconnectDelayMs(it)})
    }
}
