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
        assertEquals(RoutingBlocker.DATA_SAVER,RoutingBlocker.evaluate(dataSaver=DataSaverState.RESTRICTED))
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
    @Test fun mapsAllAndroidDataSaverStates(){
        assertEquals(DataSaverState.OFF,DataSaverState.fromStatus(1))
        assertEquals(DataSaverState.EXEMPT,DataSaverState.fromStatus(2))
        assertEquals(DataSaverState.RESTRICTED,DataSaverState.fromStatus(3))
        assertEquals(DataSaverState.UNKNOWN,DataSaverState.fromStatus(0))
        assertEquals(DataSaverState.UNKNOWN,DataSaverState.fromStatus(null))
    }
    @Test fun appExemptionCannotAuthorizeOtherUidRouting(){
        assertEquals(RoutingBlocker.DATA_SAVER_EXEMPT,RoutingBlocker.evaluate(dataSaver=DataSaverState.EXEMPT))
        assertEquals(RoutingBlocker.DATA_SAVER_UNKNOWN,RoutingBlocker.evaluate(dataSaver=DataSaverState.UNKNOWN))
        assertEquals(RoutingBlocker.NONE,RoutingBlocker.evaluate(dataSaver=DataSaverState.OFF))
    }
    @Test fun pluggingInDoesNotChangeDataSaverOrBatterySaver(){
        val unplugged=DevicePolicySnapshot(DataSaverState.RESTRICTED,false,1,false,false,true)
        val plugged=unplugged.copy(plugged=true,charging=false)
        val charging=plugged.copy(charging=true)
        assertEquals("Plugged in / not charging",plugged.powerLabel)
        for(snapshot in listOf(unplugged,plugged,charging)){
            assertEquals(RoutingBlocker.DATA_SAVER,RoutingBlocker.evaluate(dataSaver=snapshot.dataSaver,powerSave=snapshot.batterySaver==true))
        }
        assertEquals(RoutingBlocker.THERMAL,RoutingBlocker.evaluate(severeThermal=true,dataSaver=charging.dataSaver))
    }
    @Test fun multipleRestrictionsNeverAdmitWrite(){
        assertEquals(RoutingBlocker.BATTERY_SAVER,RoutingBlocker.evaluate(powerSave=true,dataSaver=DataSaverState.RESTRICTED,mobileReady=false))
        assertEquals(RoutingBlocker.COMMUNICATION,RoutingBlocker.evaluate(communicationClear=false,cellularReady=false))
    }
}
