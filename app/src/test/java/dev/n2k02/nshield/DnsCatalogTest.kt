package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class DnsCatalogTest{
 @Test fun endpointValidation(){
    assertEquals("https://example.com/dns-query",DnsCatalog.validUrl(" https://example.com/dns-query "))
    assertNotNull(DnsCatalog.validUrl("https://dns.example.com:8443/custom/path"))
    listOf("http://example.com/dns-query","https://user@example.com/dns-query","https://example.com/dns-query#fragment","https://example.com","https://example.com:99999/dns-query","https://exa mple.com/dns-query","").forEach{assertNull(it,DnsCatalog.validUrl(it))}
 }
 @Test fun names(){assertEquals("Custom",DnsCatalog.validName(" Custom "));assertNull(DnsCatalog.validName(" "));assertNull(DnsCatalog.validName("bad\nname"))}
}
