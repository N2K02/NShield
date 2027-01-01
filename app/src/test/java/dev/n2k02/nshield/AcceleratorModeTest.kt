package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class AcceleratorModeTest{
    @Test fun selectsApprovedRelayFirst(){
        assertEquals(AcceleratorMode.Choice.BONDING,AcceleratorMode.choose(true,false,true,true,true,true))
        assertEquals(AcceleratorMode.Choice.BONDING,AcceleratorMode.choose(true,false,true,true,true,false))
    }
    @Test fun defaultsToNativeAndNeverReplacesExistingVpn(){
        assertEquals(AcceleratorMode.Choice.SYSTEM,AcceleratorMode.choose(true,false,false,false,true,true))
        assertEquals(AcceleratorMode.Choice.SYSTEM,AcceleratorMode.choose(true,false,true,false,true,true))
        assertEquals(AcceleratorMode.Choice.SYSTEM,AcceleratorMode.choose(true,false,true,true,false,true))
        assertEquals(AcceleratorMode.Choice.BLOCKED,AcceleratorMode.choose(true,true,true,true,true,true))
        assertEquals(AcceleratorMode.Choice.BLOCKED,AcceleratorMode.choose(false,false,true,true,true,true))
        assertEquals(AcceleratorMode.Choice.SETUP,AcceleratorMode.choose(true,false,false,false,true,false))
    }
}
