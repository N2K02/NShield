package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class BondingConfigTest {
    @Test fun validRelay(){
        val c=BondingConfig.parse("Relay.Example.org","192.0.2.5","8443","8444","client")!!
        assertEquals("relay.example.org",c.host);assertArrayEquals(byteArrayOf(192.toByte(),0,2,5),c.addressBytes())
    }
    @Test fun rejectsInvalidIdentityAddressPortsAndAlias(){
        fun parse(h:String="relay.example.org",ip:String="192.0.2.5",w:String="8443",m:String="8444",a:String="client")=BondingConfig.parse(h,ip,w,m,a)
        for(h in listOf("https://relay.example.org","*.example.org","192.0.2.5","a..org","-a.org"))assertNull(parse(h=h))
        for(ip in listOf("10.77.0.1","10.77.0.2","127.0.0.1","0.0.0.0","224.1.1.1","192.0.2.256","192.000.2.5","relay.example.org","::1"))assertNull(parse(ip=ip))
        assertNull(parse(w="0"));assertNull(parse(m="65536"));assertNull(parse(m="8443"));assertNull(parse(a=" "))
    }
}
