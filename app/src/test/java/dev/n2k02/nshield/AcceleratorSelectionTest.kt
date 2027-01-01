package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class AcceleratorSelectionTest{
    @Test fun eligibleSystemAndInstalledAppUid(){
        assertTrue(AcceleratorSelection.eligible(10001,10378,true,false,true,true))
        assertFalse(AcceleratorSelection.eligible(1000,10378,true,false,true,true))
        assertFalse(AcceleratorSelection.eligible(10378,10378,true,false,true,true))
        assertFalse(AcceleratorSelection.eligible(110001,10378,true,false,true,true))
        assertFalse(AcceleratorSelection.eligible(10001,10378,true,true,true,true))
        assertFalse(AcceleratorSelection.eligible(10001,10378,true,false,true,false))
        assertFalse(AcceleratorSelection.eligible(10001,10378,false,false,true,true))
        assertFalse(AcceleratorSelection.eligible(10001,10378,true,false,false,true))
    }
    @Test fun optOutOnlyAndFilters(){
        val system=AcceleratorApp(InstalledApp("sys.app","System app"),10001,true)
        val user=AcceleratorApp(InstalledApp("user.app","User app"),10002,false)
        val protected=AcceleratorApp(InstalledApp("android","Android"),null,true)
        val apps=listOf(system,user,protected)
        assertTrue(AcceleratorSelection.enabled(system,emptySet()))
        assertTrue(AcceleratorSelection.enabled(user,emptySet()))
        assertFalse(AcceleratorSelection.enabled(protected,emptySet()))
        val excluded=setOf("user.app")
        assertEquals(listOf(system),AcceleratorSelection.filter(apps,excluded,AcceleratorFilter.ENABLED,""))
        assertEquals(listOf(protected,user),AcceleratorSelection.filter(apps,excluded,AcceleratorFilter.DISABLED,""))
        assertEquals(listOf(protected,system),AcceleratorSelection.filter(apps,excluded,AcceleratorFilter.SYSTEM,""))
        assertEquals(listOf(user),AcceleratorSelection.filter(apps,excluded,AcceleratorFilter.INSTALLED,"USER"))
    }
}
