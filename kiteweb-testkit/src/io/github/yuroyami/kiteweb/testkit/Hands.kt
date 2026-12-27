package io.github.yuroyami.kiteweb.testkit

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.protocol.ToPage

/** The messages of `wpt/driver.js`, which plays a person for the Web Platform Tests. */
@InternalKiteWebApi
public object Hands {
    /** One message from its words, which tabs separate. */
    public fun message(line: String): ToPage {
        val w = line.split('\t')
        fun f(i: Int) = w[i].toFloat()
        fun n(i: Int) = w[i].toDouble().toInt()
        return when (w[0]) {
            "p" -> ToPage.Pointer(w[1], n(2), w[3], f(4), f(5), n(6), n(7), f(8), n(9), n(10))
            "k" -> ToPage.Key(w[1] == "true", w[2], w[3], n(4), n(5), false, w[6])
            "w" -> ToPage.Wheel(f(1), f(2), f(3), f(4), n(5))
            else -> throw IllegalArgumentException("Nothing is called ${w[0]}.")
        }
    }
}
