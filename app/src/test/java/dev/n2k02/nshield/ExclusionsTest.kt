package dev.n2k02.nshield
import org.junit.Test
import org.junit.Assert.*
class ExclusionsTest{
 @Test fun noDefaultExclusions(){assertTrue(Exclusions.DEFAULT.isEmpty());assertFalse("com.google.android.apps.youtube.music" in Exclusions.DEFAULT)}
 @Test fun explicitChoicePreserved(){assertEquals(setOf("com.google.android.apps.youtube.music"),AppSelection.sanitize(setOf("com.google.android.apps.youtube.music"),"dev.n2k02.nshield"))}
}
