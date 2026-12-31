package dev.n2k02.nshield
import org.junit.Test
import org.junit.Assert.*
class RulesTest {
    @Test fun validatesAndDeduplicates() { assertEquals("example.com\nsub.example.com", Rules.normalize("EXAMPLE.COM.\nhttps://bad\nsub.example.com\nexample.com\n..")) }
    @Test fun bounded() { assertEquals(4096, Rules.normalize((1..5000).joinToString("\n"){ "a" + it + ".test" }).lines().size) }
}
