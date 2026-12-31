package dev.n2k02.nshield
import org.junit.Test
import org.junit.Assert.*
class ExclusionsTest{
    @Test fun noDefaultExclusions(){assertTrue(Exclusions.DEFAULT.isEmpty());assertFalse("com.google.android.apps.youtube.music" in Exclusions.DEFAULT)}
    @Test fun exclusionWins(){assertEquals(setOf("com.example.game"),Exclusions.blocked(setOf("com.example.game","com.google.android.apps.youtube.music"),setOf("com.google.android.apps.youtube.music"),"dev.n2k02.nshield"))}
    @Test fun selfAlwaysExcluded(){assertEquals(setOf("dev.n2k02.nshield"),Exclusions.excluded(emptySet(),"dev.n2k02.nshield"))}
    @Test fun allExcludedNeverCapturesEverything(){assertTrue(Exclusions.blocked(setOf("com.example.app"),setOf("com.example.app"),"dev.n2k02.nshield").isEmpty())}
}
