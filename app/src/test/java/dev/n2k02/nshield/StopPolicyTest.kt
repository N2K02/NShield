package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class StopPolicyTest {
    @Test fun orphanPolicyStillNeedsStop(){assertTrue(StopPolicy.needsStop("Stopped",false,false,true));assertTrue(StopPolicy.canRestore(false,false,"Stopped"));assertFalse(StopPolicy.completed("Stopped",false,false,true))}
    @Test fun waitForBothEngines(){assertFalse(StopPolicy.canRestore(true,false,"Stopped"));assertFalse(StopPolicy.canRestore(false,true,"Stopped"));assertFalse(StopPolicy.canRestore(false,false,"Stopping protection"));assertTrue(StopPolicy.completed("Stopped",false,false,false))}
    @Test fun restoreAllowsOnlySameUidSet(){assertTrue(UidPreference.canRestore("10002;10001","10001;10002"));assertFalse(UidPreference.canRestore("10001;10003","10001;10002"));assertFalse(UidPreference.canRestore("invalid","10001"));assertFalse(UidPreference.canRestore(null,"10001"))}
}
