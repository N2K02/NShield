package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class ForegroundProtectionTest{
    @Test fun protectsLongRunningAndRecentlyPaused(){
        val f=ForegroundProtection(3_600_000)
        f.resume("long",1000);f.resume("old",2000);f.pause("old",3000)
        f.resume("recent",3_500_000);f.pause("recent",3_550_000)
        assertEquals(setOf("long","recent"),f.protectedPackages())
    }
    @Test fun rejectsEmptyAndOutOfOrder(){
        val f=ForegroundProtection(10000);assertNull(f.protectedPackages())
        f.resume("a",5000);f.pause("a",4000);assertNull(f.protectedPackages())
    }
}
