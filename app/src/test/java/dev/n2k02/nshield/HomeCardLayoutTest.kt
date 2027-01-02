package dev.n2k02.nshield

import org.junit.Assert.*
import org.junit.Test

class HomeCardLayoutTest {
    @Test fun equalColumnsOnStandardPhone(){
        assertTrue(HomeCardLayout.sideBySide(340f,1f))
        assertTrue(HomeCardLayout.sideBySide(360f,1.2f))
    }
    @Test fun stacksForNarrowWindowsAndLargerText(){
        assertFalse(HomeCardLayout.sideBySide(339f,1f))
        assertFalse(HomeCardLayout.sideBySide(400f,1.21f))
        assertFalse(HomeCardLayout.sideBySide(280f,1.5f))
    }
}
