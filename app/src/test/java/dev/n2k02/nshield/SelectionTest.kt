package dev.n2k02.nshield
import org.junit.Test
import org.junit.Assert.*
class SelectionTest{
    @Test fun rejectsSelfAndMalformed(){assertEquals(setOf("com.example.app"),AppSelection.sanitize(setOf("com.example.app","self.app","bad/name",""),"self.app"))}
    @Test fun bounded(){assertEquals(256,AppSelection.sanitize((1..300).map{"com.app"+it}.toSet(),"self.app").size)}
    @Test fun resolverFallback(){assertEquals(Resolver.GOOGLE,Resolver.parse("invalid"));assertEquals(Resolver.QUAD9,Resolver.parse("QUAD9"))}
}
