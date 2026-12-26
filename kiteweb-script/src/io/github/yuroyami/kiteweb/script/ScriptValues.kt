package io.github.yuroyami.kiteweb.script

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/** The value `undefined`. The Kotlin value `null` stands for the script value `null`. */
@InternalKiteWebApi
public object Undefined {
    override fun toString(): String = "undefined"
}

/** An object of Kotlin as the script sees it. [realm] and [tree] matter only on the way in, when the script has no object for it yet. */
@InternalKiteWebApi
public class HostObject(public val id: Int, public val iface: Int, public val realm: Int = 0, public val tree: Int = 0) {
    override fun equals(other: Any?): Boolean = other is HostObject && other.id == id
    override fun hashCode(): Int = id
    override fun toString(): String = "host object $id of interface $iface"
}

/** An object or a function of the script that Kotlin holds. [ScriptEngine.drop] lets it go. */
@InternalKiteWebApi
public class ScriptHandle(public val number: Int, public val isFunction: Boolean) {
    override fun equals(other: Any?): Boolean = other is ScriptHandle && other.number == number
    override fun hashCode(): Int = number
}

/** The bytes of an ArrayBuffer, on their way in. */
@InternalKiteWebApi
public class ScriptBytes(public val bytes: ByteArray)

/** A text that the engine parses as JSON, on its way in. */
@InternalKiteWebApi
public class ScriptJson(public val text: String)

/**
 * An error for the script: a DOMException with this [name], or a TypeError or RangeError when that is the [name].
 */
@InternalKiteWebApi
public class ScriptError(public val name: String, message: String) : RuntimeException(message)

/** The script threw. [value] is what it threw, and the caller drops it when it is a handle. */
@InternalKiteWebApi
public class ScriptThrow(public val value: Any?, public val isStop: Boolean) : RuntimeException("the script threw $value")

/** The cage has ended, and with it the scripts of its page. */
@InternalKiteWebApi
public class CageEnded(public val reason: String) : RuntimeException("the script engine has ended: $reason")
