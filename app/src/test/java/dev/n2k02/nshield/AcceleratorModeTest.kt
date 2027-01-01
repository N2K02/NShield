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
        assertEquals(AcceleratorMode.Choice.RELAY,AcceleratorMode.choose(true,false,false,false,true,false))
    }

    @Test fun relayStartupRespectsSessionOwnership(){
        assertTrue(RelayLaunch.canStart(false,false,false,false,"Stopped",false))
        assertTrue(RelayLaunch.canStart(true,true,false,true,"System routing active",false))
        assertFalse(RelayLaunch.canStart(false,false,false,true,"Stopped",false))
        assertFalse(RelayLaunch.canStart(false,true,false,false,"Stopped",false))
        assertFalse(RelayLaunch.canStart(true,false,false,false,"Stopped",false))
        assertFalse(RelayLaunch.canStart(true,true,true,false,"System routing active",false))
        assertFalse(RelayLaunch.canStart(true,true,false,false,"System routing active",true))
    }
}
