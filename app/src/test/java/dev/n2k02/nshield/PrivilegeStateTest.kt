package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class PrivilegeStateTest{
 @Test fun connectionAndOptionalUsage(){
    val offline=PrivilegeState(ShellConnection.OFFLINE,true,true)
    assertFalse(offline.serverOnline);assertFalse(offline.shellAuthorized);assertFalse(offline.ready)
    val allowed=PrivilegeState(ShellConnection.AUTHORIZED,true,true)
    assertTrue(allowed.serverOnline);assertTrue(allowed.shellAuthorized);assertTrue(allowed.ready);assertFalse(allowed.usageGranted)
    assertTrue(allowed.copy(usageGranted=true).ready)
 }
 @Test fun setupActions(){
    assertEquals(SetupAction.CONNECT,PrivilegeState(ShellConnection.OFFLINE,true,true).action)
    assertEquals(SetupAction.AUTHORIZE,PrivilegeState(ShellConnection.UNAUTHORIZED,true,true).action)
    assertEquals(SetupAction.GRANT,PrivilegeState(ShellConnection.AUTHORIZED,false,true).action)
    assertEquals(SetupAction.GRANT_UNAVAILABLE,PrivilegeState(ShellConnection.AUTHORIZED,false,true,listOf(ShellGrant("WRITE_SECURE_SETTINGS",false))).action)
    assertTrue(PrivilegeState(ShellConnection.AUTHORIZED,true,true,listOf(ShellGrant("NETWORK_STACK",false))).ready)
    assertEquals(SetupAction.UNAVAILABLE,PrivilegeState(ShellConnection.AUTHORIZED,true,false).action)
 }
}
