@file:OptIn(io.github.yuroyami.kiteweb.base.InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import kotlin.test.*

class DeviceFontsTest {
    @Test fun findsFonts() {
        val t = System.nanoTime(); val sans = DeviceFonts.generic("sans-serif", null); println("$sans in ${(System.nanoTime() - t) / 1000000} ms")
        assertTrue(DeviceFonts.family(sans[0]).any { 400 in it.weights && it.slant == 0 })
        for ((w, l) in listOf(0x41 to null, 0x4E00 to "ja", 0x0E01 to null, 0x2603 to null)) println("${w.toString(16)} ${DeviceFonts.fallback(w, l, 400, false)?.name}")
        println((System.nanoTime() - t) / 1000000)
        assertTrue(DeviceFonts.family("Arial").size >= 4); assertNull(DeviceFonts.fallback(0xE1234, null, 400, false))
    }
}
