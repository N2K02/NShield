package dev.n2k02.nshield

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class HomePowerPolicyTest {
    @Test fun powerSwitchAllowsSafeTransitionsOnly(){
        assertTrue(HomePowerPolicy.canToggle(false,false,false))
        assertTrue(HomePowerPolicy.canToggle(false,true,true))
        assertTrue(HomePowerPolicy.canToggle(false,true,false))
        assertFalse(HomePowerPolicy.canToggle(false,false,true))
        for(on in listOf(false,true)) for(cleanup in listOf(false,true))
            assertFalse(HomePowerPolicy.canToggle(true,on,cleanup))
    }
    @Test fun homeUsesPersistentMaterialSwitchAndKeepsRecovery(){
        val path="app/src/main/java/dev/n2k02/nshield/MainActivity.kt"
        val home=listOf(File(path),File("../$path")).first{it.isFile}.readText()
        assertTrue(home.contains("Switch(checked=desiredEnabled,onCheckedChange="))
        assertTrue(home.contains("val desiredEnabled by ShieldRun.enabled.collectAsState()"))
        assertTrue(home.contains("if(enabled)startNative()else stop()"))
        assertTrue(home.contains("Restore original routing"))
        assertTrue(home.contains("if(mobileSingle)") && home.contains("else if(wifiSingle)"))
        assertTrue(home.indexOf("Switch(checked=desiredEnabled") < home.indexOf("HomeHeading(\"Live traffic\")"))
    }
}
