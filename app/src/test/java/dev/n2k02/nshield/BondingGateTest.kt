package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class BondingGateTest{
    @Test fun exclusiveModes(){
        assertTrue(BondingGate.mayStart(false,"Stopped",false,false))
        assertFalse(BondingGate.mayStart(true,"Stopped",false,false))
        assertFalse(BondingGate.mayStart(false,"Starting native routing",false,false))
        assertFalse(BondingGate.mayStart(false,"Stopped",true,false))
        assertFalse(BondingGate.mayStart(false,"Stopped",false,true))
    }
    @Test fun failClosedInputAndAllowlist(){
        assertTrue(BondingGate.validPort(443));assertFalse(BondingGate.validPort(0));assertFalse(BondingGate.validPort(65536))
        assertTrue(BondingGate.validLinkSize(80));assertFalse(BondingGate.validLinkSize(8193))
        assertTrue(BondingGate.validAllowlist(mapOf(10001 to "app.one")))
        assertFalse(BondingGate.validAllowlist(emptyMap()))
        assertFalse(BondingGate.validAllowlist(mapOf(1000 to "android")))
        assertFalse(BondingGate.validAllowlist(mapOf(10001 to "app.one",10002 to "app.one")))
    }
}
