package io.github.yuroyami.kiteweb.script

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/**
 * Describes interfaces of the web to the engine. The C code makes prototypes and converts arguments by it.
 *
 * The types of arguments are one letter each: `S` text, `N` text where null is empty, `b` boolean, `i` long, `u` unsigned
 * long, `h` unsigned short, `j` short, `y` octet, `l` long long, `d` double, `f` unrestricted double, `c` function, `C` object with a
 * callback, `D` dictionary, `z` bytes or any value, `a` any value, `o` and `w` a host object with the number of its interface after it
 * (`w` also takes a text). Before a type, `?` allows null, `!` starts the optional ones and `*` the rest.
 */
@InternalKiteWebApi
public class InterfaceTable {
    @InternalKiteWebApi
    public class Member internal constructor(
        internal val kind: Int, public val name: String, internal val flags: Int, internal val required: Int,
        internal val setter: Int, internal val types: ByteArray, internal val constant: Double, internal val alias: String,
    )

    @InternalKiteWebApi
    public inner class Interface internal constructor(public val name: String, public val number: Int, internal val parent: Int, internal val flags: Int) {
        internal val members = ArrayList<Member>()
        internal val special = IntArray(8) { -1 }

        private fun add(member: Member): Int {
            check(number == interfaces.size - 1) { "the members of an interface come right after it" }
            members.add(member)
            return memberCount++
        }

        public fun method(name: String, types: ByteArray, required: Int, flags: Int = 0, isStatic: Boolean = false): Int =
            add(Member(if (isStatic) 4 else 2, name, flags, required, -1, types, 0.0, ""))

        /** An attribute. The number of its setter is one less, when it has one. */
        public fun attribute(name: String, setterTypes: ByteArray?, flags: Int = 0, isStatic: Boolean = false): Int {
            val setter = if (setterTypes != null) add(Member(7, name, flags, 1, -1, setterTypes, 0.0, "")) else -1
            return add(Member(if (isStatic) 5 else 1, name, flags, 0, setter, ByteArray(0), 0.0, ""))
        }

        /** An `on...` attribute. The engine's own scripts keep its value. */
        public fun handler(name: String) { add(Member(9, name, 0, 0, -1, ByteArray(0), 0.0, "")) }
        public fun constant(name: String, value: Double) { add(Member(3, name, 0, 0, -1, ByteArray(0), value, "")) }

        /** Another name for a member, or with `@` before it for a function of Array.prototype. */
        public fun alias(name: String, of: String, flags: Int = 0) { add(Member(6, name, flags, 0, -1, ByteArray(0), 0.0, of)) }

        /** A member without a name, for [special]. */
        public fun hidden(name: String, types: ByteArray, required: Int): Int = add(Member(2, name, HIDDEN, required, -1, types, 0.0, ""))

        /** Says which member answers for `new`, `length`, `obj[0]` and `obj.name`: the constants of [Special]. */
        public fun special(which: Int, member: Int) { special[which] = member }
    }

    private val interfaces = ArrayList<Interface>()
    public var memberCount: Int = 0
        private set

    public fun add(name: String, parent: Int, flags: Int = 0): Interface {
        require(parent < interfaces.size)
        return Interface(name, interfaces.size, parent, flags).also { interfaces.add(it) }
    }

    public operator fun get(number: Int): Interface = interfaces[number]
    public val size: Int get() = interfaces.size

    public fun encode(): ByteArray {
        var out = ByteArray(1 shl 16)
        var n = 0
        fun byte(v: Int) {
            if (n == out.size) out = out.copyOf(n * 2)
            out[n++] = v.toByte()
        }
        fun short(v: Int) { byte(v); byte(v shr 8) }
        fun text(s: String) { val b = s.encodeToByteArray(); require(b.size < 256); byte(b.size); b.forEach { byte(it.toInt()) } }
        short(interfaces.size)
        short(memberCount)
        for (i in interfaces) {
            text(i.name)
            short(i.parent)
            short(i.flags)
            i.special.forEach { short(it) }
            short(i.members.size)
            for (m in i.members) {
                byte(m.kind)
                text(m.name)
                byte(m.flags)
                byte(m.required)
                short(m.setter)
                byte(m.types.size)
                m.types.forEach { byte(it.toInt()) }
                if (m.kind == 3) { val bits = m.constant.toRawBits(); for (k in 0..7) byte((bits ushr (8 * k)).toInt()) }
                if (m.kind == 6) text(m.alias)
            }
        }
        return out.copyOf(n)
    }

    public object Special {
        public const val CONSTRUCTOR: Int = 0
        public const val LENGTH: Int = 1
        public const val INDEX_GET: Int = 2
        public const val INDEX_SET: Int = 3
        public const val NAME_GET: Int = 4
        public const val NAME_SET: Int = 5
        public const val NAME_DELETE: Int = 6
        public const val NAME_LIST: Int = 7
    }

    public companion object {
        // Flags of an interface.
        public const val NO_OBJECT: Int = 1
        public const val GLOBAL: Int = 4
        public const val NAMESPACE: Int = 8
        public const val OVERRIDES: Int = 16
        public const val CALLABLE: Int = 32
        public const val HIDDEN_NAMES: Int = 64

        /** The constructor gets the class that was called and nothing else. */
        public const val NEW_TARGET: Int = 128

        // Flags of a member.
        public const val UNFORGEABLE: Int = 1
        public const val SYMBOL: Int = 2
        public const val LENIENT: Int = 4
        internal const val HIDDEN: Int = 8
        public const val PROMISE: Int = 16
        public const val REPLACEABLE: Int = 32

        /** The type of an argument that is a host object of the interface [number]. */
        public fun hostType(number: Int, orText: Boolean = false): ByteArray = byteArrayOf((if (orText) 'w' else 'o').code.toByte(), number.toByte(), (number shr 8).toByte())
    }
}
