package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class VpnFreeAdmissionTest {
    @Test fun existingVpnOrProxyIsNotBypassed(){
        assertEquals(RoutingBlocker.VPN_OR_PROXY,RoutingBlocker.evaluate(vpnOrProxy=true))
        assertEquals(RoutingBlocker.VPN_OR_PROXY,RoutingBlocker.evaluate(vpnOrProxy=true,requireMobile=false))
        assertEquals(RoutingBlocker.NONE,RoutingBlocker.evaluate(vpnOrProxy=false))
        assertEquals(RoutingBlocker.DISABLED,RoutingBlocker.evaluate(enabled=false,vpnOrProxy=true))
    }
}
