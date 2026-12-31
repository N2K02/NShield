package dev.n2k02.nshield
import org.junit.Test
import org.junit.Assert.*
class ExclusionsTest{
    @Test fun youtubeMusicDefault(){assertTrue("com.google.android.apps.youtube.music" in Exclusions.DEFAULT)}
    @Test fun exclusionWins(){assertEquals(setOf("com.example.game"),Exclusions.blocked(setOf("com.example.game","com.google.android.apps.youtube.music"),Exclusions.DEFAULT,"dev.n2k02.nshield"))}
    @Test fun selfAlwaysExcluded(){assertEquals(setOf("dev.n2k02.nshield"),Exclusions.excluded(emptySet(),"dev.n2k02.nshield"))}
    @Test fun allExcludedNeverCapturesEverything(){assertTrue(Exclusions.blocked(Exclusions.DEFAULT,Exclusions.DEFAULT,"dev.n2k02.nshield").isEmpty())}
}
