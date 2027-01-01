package dev.n2k02.nshield
import org.junit.Test
import org.junit.Assert.*
class UidPreferenceTest{
    @Test fun mergePreservesExisting(){assertEquals("1001;10001;10002",UidPreference.merge("1001;10002",setOf(10001),emptySet()))}
    @Test fun rejectUnsafe(){assertNull(UidPreference.merge("oops",setOf(10001),emptySet()));assertNull(UidPreference.merge(null,setOf(1000),emptySet()));assertNull(UidPreference.merge(null,setOf(10001),setOf(10001)))}
    @Test fun noClobber(){assertFalse(UidPreference.canRestore("10001;10002","10001"));assertTrue(UidPreference.canRestore("10001","10001"))}
    @Test fun preservesNullAndEmptySemantics(){assertEquals(emptySet<Int>(),UidPreference.parse(null));assertEquals(emptySet<Int>(),UidPreference.parse(""));assertNull(UidPreference.parse("10001;;10002"))}
    @Test fun interruptedTransitionAcceptsOnlyOwnedValues(){
        assertTrue(UidPreference.canRestoreTransition("10001;10002","10001;10003","10001;10002"))
        assertTrue(UidPreference.canRestoreTransition("10003;10001","10001;10003","10001;10002"))
        assertFalse(UidPreference.canRestoreTransition("10001;10004","10001;10003","10001;10002"))
        assertFalse(UidPreference.canRestoreTransition(null,"10001;10003",null))
    }
}
