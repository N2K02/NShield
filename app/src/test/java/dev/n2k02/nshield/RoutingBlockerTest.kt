package dev.n2k02.nshield

import org.junit.Assert.assertEquals
import org.junit.Test

class RoutingBlockerTest {
    @Test fun allowsOnlyClearPolicy(){
        assertEquals(RoutingBlocker.NONE,RoutingBlocker.evaluate())
    }
    @Test fun identifiesEachProtection(){
        assertEquals(RoutingBlocker.DISABLED,RoutingBlocker.evaluate(enabled=false))
        assertEquals(RoutingBlocker.BATTERY_SAVER,RoutingBlocker.evaluate(powerSave=true))
        assertEquals(RoutingBlocker.THERMAL,RoutingBlocker.evaluate(severeThermal=true))
        assertEquals(RoutingBlocker.COMMUNICATION,RoutingBlocker.evaluate(communicationClear=false))
        assertEquals(RoutingBlocker.CELLULAR,RoutingBlocker.evaluate(cellularReady=false))
        assertEquals(RoutingBlocker.DATA_SAVER,RoutingBlocker.evaluate(dataSaver=true))
        assertEquals(RoutingBlocker.WIFI,RoutingBlocker.evaluate(wifiReady=false))
        assertEquals(RoutingBlocker.MOBILE,RoutingBlocker.evaluate(mobileReady=false))
    }
    @Test fun usageAccessRequiredBeforeNetworkAcquisition(){
        assertEquals(RoutingBlocker.USAGE_ACCESS,RoutingBlocker.evaluate(usageAllowed=false,requireMobile=false,mobileReady=false))
        assertEquals(RoutingBlocker.NONE,RoutingBlocker.evaluate(requireMobile=false,mobileReady=false))
        assertEquals(RoutingBlocker.MOBILE,RoutingBlocker.evaluate(requireMobile=true,mobileReady=false))
        assertEquals(RoutingBlocker.WIFI,RoutingBlocker.evaluate(requireMobile=false,wifiReady=false,mobileReady=false))
    }
    @Test fun policyRecoveryStillRequiresAllOtherChecks(){
        assertEquals(RoutingBlocker.BATTERY_SAVER,RoutingBlocker.evaluate(powerSave=true,usageAllowed=false))
        assertEquals(RoutingBlocker.USAGE_ACCESS,RoutingBlocker.evaluate(powerSave=false,usageAllowed=false))
        assertEquals(RoutingBlocker.NONE,RoutingBlocker.evaluate(powerSave=false,usageAllowed=true))
        assertEquals(RoutingBlocker.DISABLED,RoutingBlocker.evaluate(enabled=false,requireMobile=false))
        assertEquals(RoutingBlocker.COMMUNICATION,RoutingBlocker.evaluate(communicationClear=false,requireMobile=false))
    }
    @Test fun multipleRestrictionsNeverAdmitWrite(){
        assertEquals(RoutingBlocker.BATTERY_SAVER,RoutingBlocker.evaluate(powerSave=true,dataSaver=true,mobileReady=false))
        assertEquals(RoutingBlocker.COMMUNICATION,RoutingBlocker.evaluate(communicationClear=false,cellularReady=false))
    }
}
