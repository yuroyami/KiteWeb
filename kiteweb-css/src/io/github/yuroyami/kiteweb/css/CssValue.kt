package io.github.yuroyami.kiteweb.css

import io.github.yuroyami.kiteweb.base.CssToken
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/** A value of a property, typed when it is parsed. Values never change. */
@InternalKiteWebApi
public sealed class CssValue {
    /** The value as CSS text, in the form that scripts read. */
    public abstract fun write(out: StringBuilder)
    override fun toString(): String = StringBuilder().also { write(it) }.toString()

    public fun isKeyword(name: String): Boolean = this is Keyword && this.name == name

    /** The items of a list with [separator]. Any other value is its own only item. */
    public fun items(separator: Char): List<CssValue> = if (this is ListValue && this.separator == separator) items else listOf(this)
    public val commaItems: List<CssValue> get() = items(',')
    public val spaceItems: List<CssValue> get() = items(' ')
}

/** A word of CSS, in lower case. */
@InternalKiteWebApi
public class Keyword private constructor(public val name: String) : CssValue() {
    override fun write(out: StringBuilder) { out.append(name) }
    override fun equals(other: Any?): Boolean = other is Keyword && other.name == name
    override fun hashCode(): Int = name.hashCode()

    public companion object {
        // Filled once, before a page can read it, so that threads can share it.
        private val known: Map<String, Keyword> = ("auto none normal inherit initial unset revert revert-layer revert-rule currentcolor block inline inline-block flex grid table hidden visible solid " +
            "left right center top bottom start end both all static relative absolute fixed sticky row column nowrap wrap repeat no-repeat scroll baseline stretch content-box border-box padding-box 0")
            .split(' ').associateWith { Keyword(it) }
        public fun of(name: String): Keyword = known[name] ?: Keyword(name)
        public val AUTO: Keyword = of("auto")
        public val NONE: Keyword = of("none")
        public val NORMAL: Keyword = of("normal")
        public val CURRENT_COLOR: Keyword = of("currentcolor")
    }
}

@InternalKiteWebApi
public class NumberValue(public val value: Double, public val isInteger: Boolean = false) : CssValue() {
    override fun write(out: StringBuilder) { out.append(CssToken.formatNumber(value)) }
    override fun equals(other: Any?): Boolean = other is NumberValue && other.value == value
    override fun hashCode(): Int = value.hashCode()
    public companion object {
        public val ZERO: NumberValue = NumberValue(0.0, true)
        public val ONE: NumberValue = NumberValue(1.0, true)
    }
}

/** A number with a unit in lower case: a length, an angle, a time, a resolution or a flex factor. */
@InternalKiteWebApi
public class Dimension(public val value: Double, public val unit: String) : CssValue() {
    override fun write(out: StringBuilder) {
        // A number has no finite form when the arithmetic left the range.
        if (value.isNaN() || value.isInfinite()) { out.append("calc(").append(CssToken.formatNumber(value)).append(" * 1").append(unit).append(')'); return }
        out.append(CssToken.formatNumber(value)).append(if (unit == "q") "q" else unit)
    }
    override fun equals(other: Any?): Boolean = other is Dimension && other.value == value && other.unit == unit
    override fun hashCode(): Int = value.hashCode() * 31 + unit.hashCode()
    public companion object {
        public val ZERO: Dimension = Dimension(0.0, "px")
        public fun px(value: Double): Dimension = if (value == 0.0) ZERO else Dimension(value, "px")
    }
}

@InternalKiteWebApi
public class Percentage(public val value: Double) : CssValue() {
    override fun write(out: StringBuilder) {
        if (value.isNaN() || value.isInfinite()) { out.append("calc(").append(CssToken.formatNumber(value)).append(" * 1%)"); return }
        out.append(CssToken.formatNumber(value)).append('%')
    }
    override fun equals(other: Any?): Boolean = other is Percentage && other.value == value
    override fun hashCode(): Int = value.hashCode() * 31 + 7
}

/** `calc()` and its family. */
@InternalKiteWebApi
public class CalcValue(
    public val node: CalcNode,
    public val type: CalcType,
    /** The range of the property. A result outside of it is moved to its edge. */
    public val min: Double = Double.NEGATIVE_INFINITY,
    public val max: Double = Double.POSITIVE_INFINITY,
    public val isInteger: Boolean = false,
) : CssValue() {
    override fun write(out: StringBuilder) { Calc.write(out, node) }
    override fun equals(other: Any?): Boolean = other is CalcValue && other.toString() == toString()
    override fun hashCode(): Int = toString().hashCode()
}

@InternalKiteWebApi
public class StringValue(public val text: String) : CssValue() {
    override fun write(out: StringBuilder) { CssToken.writeString(out, text) }
    override fun equals(other: Any?): Boolean = other is StringValue && other.text == text
    override fun hashCode(): Int = text.hashCode() + 1
}

/** A name that the page made up. */
@InternalKiteWebApi
public class Ident(public val name: String) : CssValue() {
    override fun write(out: StringBuilder) { CssToken.writeIdent(out, name) }
    override fun equals(other: Any?): Boolean = other is Ident && other.name == name
    override fun hashCode(): Int = name.hashCode() + 2
}

@InternalKiteWebApi
public class UrlValue(
    /** What the style sheet says. */
    public val text: String,
    /** The whole address, or null as long as the value is not computed. */
    public val resolved: String? = null,
    /** Where a relative address starts, when it is not the address of the page. */
    public val base: String? = null,
) : CssValue() {
    override fun write(out: StringBuilder) { out.append("url("); CssToken.writeString(out, resolved ?: text); out.append(')') }
    override fun equals(other: Any?): Boolean = other is UrlValue && other.text == text && other.resolved == resolved && other.base == base
    override fun hashCode(): Int = text.hashCode() + 3
}

@InternalKiteWebApi
public class FunctionValue(public val name: String, public val argument: CssValue?) : CssValue() {
    /** The arguments between the commas. */
    public val arguments: List<CssValue> get() = argument?.commaItems ?: emptyList()
    override fun write(out: StringBuilder) { out.append(name).append('('); argument?.write(out); out.append(')') }
    override fun equals(other: Any?): Boolean = other is FunctionValue && other.name == name && other.argument == argument
    override fun hashCode(): Int = name.hashCode() * 31 + argument.hashCode()
}

/** Values with spaces or commas between them. A slash is an item of a list with spaces. */
@InternalKiteWebApi
public class ListValue(public val items: List<CssValue>, public val separator: Char) : CssValue() {
    override fun write(out: StringBuilder) {
        for (i in items.indices) {
            if (i > 0) if (separator == ',') out.append(", ") else out.append(' ')
            items[i].write(out)
        }
    }
    override fun equals(other: Any?): Boolean = other is ListValue && other.separator == separator && other.items == items
    override fun hashCode(): Int = items.hashCode()
    public companion object {
        public fun spaces(items: List<CssValue>): CssValue = if (items.size == 1) items[0] else ListValue(items, ' ')
        public fun spaces(vararg items: CssValue): CssValue = spaces(items.asList())
        public fun commas(items: List<CssValue>): CssValue = if (items.size == 1) items[0] else ListValue(items, ',')
    }
}

/** The `/` in values such as `1px / 2px`. */
@InternalKiteWebApi
public object Slash : CssValue() { override fun write(out: StringBuilder) { out.append('/') } }

/** Names of grid lines: `[a b]`. */
@InternalKiteWebApi
public class LineNames(public val names: List<String>) : CssValue() {
    override fun write(out: StringBuilder) {
        out.append('[')
        names.forEachIndexed { i, n -> if (i > 0) out.append(' '); CssToken.writeIdent(out, n) }
        out.append(']')
    }
    override fun equals(other: Any?): Boolean = other is LineNames && other.names == names
    override fun hashCode(): Int = names.hashCode()
}

/** `inherit`, `initial`, `unset`, `revert`, `revert-layer` and `revert-rule`, which every property takes. */
@InternalKiteWebApi
public class WideKeyword private constructor(public val name: String) : CssValue() {
    override fun write(out: StringBuilder) { out.append(name) }
    public companion object {
        public val INHERIT: WideKeyword = WideKeyword("inherit")
        public val INITIAL: WideKeyword = WideKeyword("initial")
        public val UNSET: WideKeyword = WideKeyword("unset")
        public val REVERT: WideKeyword = WideKeyword("revert")
        public val REVERT_LAYER: WideKeyword = WideKeyword("revert-layer")
        public val REVERT_RULE: WideKeyword = WideKeyword("revert-rule")
        private val all = listOf(INHERIT, INITIAL, UNSET, REVERT, REVERT_LAYER, REVERT_RULE)
        public fun of(name: String): WideKeyword? = all.firstOrNull { CssToken.equalsAscii(it.name, name) }
    }
}

/** Tokens that wait for `var()`, or the value of a custom property. */
@InternalKiteWebApi
public class TokenValue(
    public val tokens: List<CssToken>,
    /** The text as the page wrote it. */
    public val text: String,
    /** The shorthand that these tokens belong to, or -1. */
    public val shorthand: Int = -1,
    public val base: String? = null,
) : CssValue() {
    override fun write(out: StringBuilder) { if (shorthand < 0) out.append(text) }
    override fun equals(other: Any?): Boolean = other is TokenValue && other.text == text && other.shorthand == shorthand
    override fun hashCode(): Int = text.hashCode()
}
