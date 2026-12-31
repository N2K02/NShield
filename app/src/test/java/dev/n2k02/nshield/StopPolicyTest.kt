package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class StopPolicyTest{
 @Test fun orphanPolicyStillNeedsStop(){assertTrue(StopPolicy.needsStop("Stopped",false,true));assertTrue(StopPolicy.canRestore(false,"Stopped"));assertFalse(StopPolicy.completed("Stopped",false,true))}
 @Test fun waitForCleanup(){assertFalse(StopPolicy.canRestore(true,"Stopped"));assertFalse(StopPolicy.canRestore(false,"Stopping system routing"));assertTrue(StopPolicy.completed("Stopped",false,false))}
 @Test fun restoreOnlySameSet(){assertTrue(UidPreference.canRestore("10002;10001","10001;10002"));assertFalse(UidPreference.canRestore("10001;10003","10001;10002"))}
}
