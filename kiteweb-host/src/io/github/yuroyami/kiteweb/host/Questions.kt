package io.github.yuroyami.kiteweb.host

/** Something that only the person can decide. A view shows it until somebody answers or it is over. */
public sealed class KiteWebQuestion(/** The page that asks, such as `example.com`. */ public val host: String) {
    /** Whether somebody answered, or the page is gone. */
    public var isOver: Boolean = false; private set
    private var end: ((KiteWebQuestion) -> Unit)? = null
    internal fun whenOver(f: (KiteWebQuestion) -> Unit) { end = f }
    internal fun over() { if (isOver) return; isOver = true; end?.invoke(this) }
    internal inline fun once(f: () -> Unit) { if (!isOver) { f(); over() } }
    /** Says no. */
    public abstract fun refuse()

    /** `alert`, `confirm` and `prompt`. The scripts of the page wait for the answer. */
    public class Dialog internal constructor(host: String, public val kind: Kind, public val text: String, /** What the field of a `prompt` holds at first. */ public val value: String, private val answer: (String?) -> Unit) : KiteWebQuestion(host) {
        public enum class Kind { Alert, Confirm, Prompt }
        /** Says yes, with [text] as the answer to a prompt. */
        public fun accept(text: String = value): Unit = once { answer(text) }
        override fun refuse(): Unit = once { answer(null) }
    }
    /** The page wants to give a file. */
    public class Download internal constructor(host: String, public val url: String, public val name: String, /** The size in bytes, or null when the server does not say it. */ public val size: Long?, public val type: String, private val take: (suspend (read: suspend () -> ByteArray?) -> Unit) -> Unit, private val no: () -> Unit) : KiteWebQuestion(host) {
        /** Takes the file. [save] calls `read` until it gives null, which is the end. An exception from `read` means that the rest did not come. */
        public fun accept(save: suspend (read: suspend () -> ByteArray?) -> Unit): Unit = once { take(save) }
        override fun refuse(): Unit = once { no() }
    }
    /** An address answers only without encryption. */
    public class NoEncryption internal constructor(host: String, public val url: String, private val answer: (Boolean) -> Unit) : KiteWebQuestion(host) {
        public fun accept(): Unit = once { answer(true) }
        override fun refuse(): Unit = once { answer(false) }
    }
    /** The page wants to open another app, for example with a `tel:` address. The view opens [url] after a yes. */
    public class OtherApp internal constructor(host: String, public val url: String, private val answer: (Boolean) -> Unit) : KiteWebQuestion(host) {
        public fun accept(): Unit = once { answer(true) }
        override fun refuse(): Unit = once { answer(false) }
    }
    /** The page has not paused for five seconds. */
    public class TooSlow internal constructor(host: String, private val stop: () -> Unit, private val wait: () -> Unit) : KiteWebQuestion(host) {
        public fun stopScripts(): Unit = once { stop() }
        /** Waits on. */
        override fun refuse(): Unit = once { wait() }
        internal fun gone(): Unit = over()
    }
    /** A field wants a value that the page does not ask for itself: a date, a color, an entry of a list. */
    public class Pick internal constructor(
        host: String, /** `select`, `date`, `time`, `month`, `week`, `datetime-local`, `color`. */ public val kind: String, public val value: String, public val entries: List<Entry>, private val answer: (String?) -> Unit,
    ) : KiteWebQuestion(host) {
        public class Entry internal constructor(public val index: Int, public val text: String, public val group: String?, public val isDisabled: Boolean, public val isSelected: Boolean)
        /** Gives the field [value], in the form that HTML gives it, such as `2026-12-31`. */
        public fun accept(value: String): Unit = once { answer(value) }
        public fun accept(entry: Entry): Unit = accept(entry.index.toString())
        override fun refuse(): Unit = once { answer(null) }
    }
    /** A field wants files. */
    public class Files internal constructor(host: String, /** What the page can use, such as `image/png` or `.pdf`. */ public val accept: List<String>, public val isMultiple: Boolean, private val answer: (List<PickedFile>?) -> Unit) : KiteWebQuestion(host) {
        public fun accept(files: List<PickedFile>): Unit = once { answer(files) }
        override fun refuse(): Unit = once { answer(null) }
    }
}

/** A file that a person gives to a page. */
public class PickedFile(public val name: String, public val type: String, public val bytes: ByteArray)

/** Something that KiteWeb or the app did not let a page do. */
public class Refusal internal constructor(public val url: String, public val reason: String, /** The line in the settings of the engine that changes it, if there is one. */ public val setting: String?)

/** Why a page did not come. */
public class PageError internal constructor(public val url: String, public val message: String, public val reason: LoadException.Reason)

/** Where a page is and how far. */
public data class PageState(
    val url: String = "about:blank", val title: String = "", val icon: String? = null, val isLoading: Boolean = false,
    val canGoBack: Boolean = false, val canGoForward: Boolean = false,
    /** The page belongs to a stranger, so the bar has to show its host. */
    val isForeign: Boolean = false, val host: String = "", val isEncrypted: Boolean = false, val runsScripts: Boolean = false,
    val error: PageError? = null,
    /** The page ended because of a mistake in the engine or because its scripts used too much. The last picture stays. */
    val hasCrashed: Boolean = false,
)

/** A page wants to go to another address. */
public class NavigationRequest internal constructor(public val url: String, /** The page that wants it, or null for a call of the app. */ public val from: String?, public val byPerson: Boolean, public val isNewWindow: Boolean, public val isForeign: Boolean)

/** What to do with a [NavigationRequest]. */
public enum class Navigation {
    /** The page opens in the view. */
    Default,
    /** Nothing happens. The app may have done something itself. */
    Refuse,
    /** The browser of the system opens the address. */
    Browser,
}
