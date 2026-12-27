package io.github.yuroyami.kiteweb.host

import io.github.yuroyami.kiteweb.base.*
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import kotlin.test.*

class RulesTest {
    @Test fun signatures() {
        val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair(); val key = pair.public.encoded.takeLast(32).toByteArray()
        repeat(20) { n ->
            val m = ByteArray(n * 37) { (it * n).toByte() }
            assertContentEquals(MessageDigest.getInstance("SHA-512").digest(m), Sha512.of(m))
            val s = Signature.getInstance("Ed25519").run { initSign(pair.private); update(m); sign() }
            assertTrue(Ed25519.isSigned(m, s, key))
            assertFalse(Ed25519.isSigned(m + 1, s, key)); s[n] = (s[n] + 1).toByte(); assertFalse(Ed25519.isSigned(m, s, key))
        }
        val text = """{"number":5,"chrome":170,"off":[{"feature":"foreign-scripts","below":"1.2"}],"sites":{}}""".encodeToByteArray()
        val s = Signature.getInstance("Ed25519").run { initSign(pair.private); update(text); sign() }.joinToString("") { "%02x".format(it) }
        val r = assertNotNull(Rules.signed((s + "\n").encodeToByteArray() + text, key))
        assertTrue(r.isOff("foreign-scripts", "1.1.9")); assertFalse(r.isOff("foreign-scripts", "1.2")); assertNull(Rules.signed((s + "\n").encodeToByteArray() + text + 32, key))
    }

    @Test fun privateAddresses() {
        for (a in listOf("127.0.0.1", "10.1.2.3", "192.168.1.1", "172.16.0.1", "169.254.169.254", "0.0.0.0", "100.64.0.1", "[::1]", "[::]", "[fe80::1]", "[fd00::1]", "[::ffff:127.0.0.1]", "[64:ff9b::a00:1]", "localhost", "a.localhost", "printer.local", "router", "[ff02::1]")) assertTrue(isPrivateAddress(a), a)
        for (a in listOf("8.8.8.8", "172.32.0.1", "example.com", "[2606:4700::1111]", "[::ffff:8.8.8.8]", "localhost.example.com")) assertFalse(isPrivateAddress(a), a)
    }

    private var time = 1_000_000_000_000L
    private fun u(s: String) = KiteUrl.parse(s)!!
    @Test fun cookies() {
        val jar = CookieJar { time }; val a = u("https://www.example.com/dir/page")
        assertTrue(jar.set(a, "a=1", false, false)); assertEquals("a=1", jar.header(u("https://www.example.com/dir/x"))); assertEquals("", jar.header(u("https://www.example.com/other"))); assertEquals("", jar.header(u("https://example.com/dir/x")))
        assertTrue(jar.set(a, "b=2; Domain=example.com; Path=/", false, false)); assertEquals("b=2", jar.header(u("https://x.example.com/")))
        assertFalse(jar.set(a, "c=3; Domain=com", false, false)); assertFalse(jar.set(a, "c=3; Domain=other.com", false, false))
        assertFalse(jar.set(u("https://a.co.uk/"), "c=3; Domain=co.uk", false, false))
        assertTrue(jar.set(a, "h=1; HttpOnly; Path=/", false, false)); assertFalse("h=1" in jar.header(a, forScript = true)); assertTrue("h=1" in jar.header(a)); assertFalse(jar.set(a, "h=2; Path=/", true, false)); assertFalse(jar.set(a, "i=2; HttpOnly", true, false))
        assertTrue(jar.set(a, "e=1; Path=/; Max-Age=10", false, false)); time += 11_000; assertFalse("e=1" in jar.header(a))
        assertTrue(jar.set(a, "f=1; Path=/; Expires=Wed, 21 Oct 2099 07:28:00 GMT", false, false)); assertTrue(jar.set(a, "f=1; Path=/; Expires=Wed, 21-Oct-99 07:28:00 GMT", false, false)); assertFalse("f=1" in jar.header(a))
        assertFalse(jar.set(a, "__Host-x=1; Secure; Path=/; Domain=www.example.com", false, false)); assertTrue(jar.set(a, "__Host-x=1; Secure; Path=/", false, false)); assertFalse(jar.set(a, "__Secure-y=1", false, false))
        assertFalse(jar.set(u("http://www.example.com/"), "s=1; Secure", false, false)); assertFalse(jar.set(a, "n=1; SameSite=None", false, false))
        val b = CookieJar { time }; for (s in listOf("l=1", "s=1; SameSite=Strict", "n=1; SameSite=None; Secure")) b.set(u("https://e.com/"), s, false, false)
        assertEquals("n=1", b.header(u("https://e.com/"), isCrossSite = true)); assertEquals("l=1; n=1", b.header(u("https://e.com/"), isCrossSite = true, isTopNavigation = true)); assertEquals("l=1; s=1; n=1", b.header(u("https://e.com/")))
        assertEquals(784111777000, CookieDates.parse("Sun, 06 Nov 1994 08:49:37 GMT")); assertEquals(784111777000, CookieDates.parse("Sunday, 06-Nov-94 08:49:37 GMT")); assertEquals(784111777000, CookieDates.parse("Sun Nov  6 08:49:37 1994")); assertNull(CookieDates.parse("Sun, 31 Feb 1994 08:49:37 GMT"))
    }
}
