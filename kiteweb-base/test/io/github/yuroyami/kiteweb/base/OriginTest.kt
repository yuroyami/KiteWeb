package io.github.yuroyami.kiteweb.base

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OriginTest {
    private fun origin(address: String) = KiteOrigin.of(KiteUrl.parse(address)!!)

    @Test
    fun registeredPartOfAHost() {
        assertEquals("example.com", PublicSuffixes.registrableDomain("a.b.example.com"))
        assertEquals("example.co.uk", PublicSuffixes.registrableDomain("www.example.co.uk"))
        assertNull(PublicSuffixes.registrableDomain("co.uk"))
        assertNull(PublicSuffixes.registrableDomain("com"))
        // A wildcard rule and an exception to it.
        assertEquals("b.test.ck", PublicSuffixes.registrableDomain("a.b.test.ck"))
        assertEquals("www.ck", PublicSuffixes.registrableDomain("a.www.ck"))
        // The private part of the list: two blogs of one host are two sites.
        assertEquals("one.github.io", PublicSuffixes.registrableDomain("one.github.io"))
        assertNull(PublicSuffixes.registrableDomain("127.0.0.1"))
        assertNull(PublicSuffixes.registrableDomain("[::1]"))
        assertEquals("unknown.zzz", PublicSuffixes.registrableDomain("a.unknown.zzz"))
    }

    @Test
    fun sites() {
        assertTrue(origin("https://a.example.com/x").isSameSite(origin("https://b.example.com:8443/")))
        assertFalse(origin("https://a.example.com").isSameSite(origin("http://a.example.com")))
        assertFalse(origin("https://one.github.io").isSameSite(origin("https://two.github.io")))
    }

    @Test
    fun opaqueOriginsEqualOnlyThemselves() {
        val a = origin("data:text/html,x")
        assertTrue(a.isOpaque)
        assertEquals(a, a)
        assertNotEquals(a, origin("data:text/html,x"))
        assertEquals("null", a.toString())
    }

    @Test
    fun appAndBlobAddresses() {
        assertEquals("app://shop", origin("app://shop/index.html").toString())
        assertEquals("https://example.com", origin("blob:https://example.com/1234").toString())
        assertTrue(origin("http://127.0.0.1:8080").isTrustworthy)
        assertFalse(origin("http://127.0.0.1.example.com").isTrustworthy)
        assertFalse(origin("http://example.com").isTrustworthy)
    }
}
