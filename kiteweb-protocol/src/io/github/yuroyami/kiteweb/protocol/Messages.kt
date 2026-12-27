package io.github.yuroyami.kiteweb.protocol

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

// The two directions. Each message says in one line what it asks or tells. The number of a message is its place in [decode].

/** What both directions share. */
@InternalKiteWebApi
public sealed interface Message {
    public fun encode(to: ByteWriter)

    /** The message as bytes: its number and its fields. */
    public fun toBytes(): ByteArray = ByteWriter().also { encode(it) }.toByteArray()
}

/** What the host half tells a page. */
@InternalKiteWebApi
public sealed interface ToPage : Message {

    /** Shows an address, or the given text under that address. The options are JSON. */
    @InternalKiteWebApi
    public class Open(public val url: String, public val html: String?, public val referrer: String, public val name: String, public val scripts: Boolean, public val options: String) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(0)
            to.text(url)
            to.textOrNull(html)
            to.text(referrer)
            to.text(name)
            to.flag(scripts)
            to.text(options)
        }
    }

    /** The page ends, without asking it. */
    @InternalKiteWebApi
    public class Close : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(1)
        }
    }

    /** The head of an answer. The kind is basic, cors, opaque and so on, as in the Fetch Standard. A header :csp names the policies that a redirect broke. */
    @InternalKiteWebApi
    public class ResponseStart(public val id: Int, public val url: String, public val status: Int, public val statusText: String, public val headers: List<Pair<String, String>>, public val kind: String) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(2)
            to.int(id)
            to.text(url)
            to.int(status)
            to.text(statusText)
            to.pairs(headers)
            to.text(kind)
        }
    }

    /** The next bytes of an answer. */
    @InternalKiteWebApi
    public class ResponseData(public val id: Int, public val bytes: ByteArray) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(3)
            to.int(id)
            to.bytes(bytes)
        }
    }

    /** The answer has ended, with an error or without. An error with ! in front will come again. One with !> says where a frame goes on as a page of its own. */
    @InternalKiteWebApi
    public class ResponseEnd(public val id: Int, public val error: String?) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(4)
            to.int(id)
            to.textOrNull(error)
        }
    }

    /** The size of the view in CSS pixels, and in JSON what else media queries ask. */
    @InternalKiteWebApi
    public class Viewport(public val width: Float, public val height: Float, public val density: Float, public val screenWidth: Float, public val screenHeight: Float, public val settings: String) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(5)
            to.float(width)
            to.float(height)
            to.float(density)
            to.float(screenWidth)
            to.float(screenHeight)
            to.text(settings)
        }
    }

    /** The part of the view that a person sees after zooming, for window.visualViewport. */
    @InternalKiteWebApi
    public class Visual(public val x: Float, public val y: Float, public val width: Float, public val height: Float, public val scale: Float) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(6)
            to.float(x)
            to.float(y)
            to.float(width)
            to.float(height)
            to.float(scale)
        }
    }

    /** A picture is due. The time is in milliseconds since the page began. */
    @InternalKiteWebApi
    public class Frame(public val time: Double) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(7)
            to.double(time)
        }
    }

    /** A finger, mouse or pen did something. */
    @InternalKiteWebApi
    public class Pointer(public val kind: String, public val id: Int, public val device: String, public val x: Float, public val y: Float, public val button: Int, public val buttons: Int, public val pressure: Float, public val modifiers: Int, public val clicks: Int) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(8)
            to.text(kind)
            to.int(id)
            to.text(device)
            to.float(x)
            to.float(y)
            to.int(button)
            to.int(buttons)
            to.float(pressure)
            to.int(modifiers)
            to.int(clicks)
        }
    }

    /** A wheel or a trackpad. */
    @InternalKiteWebApi
    public class Wheel(public val x: Float, public val y: Float, public val deltaX: Float, public val deltaY: Float, public val modifiers: Int) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(9)
            to.float(x)
            to.float(y)
            to.float(deltaX)
            to.float(deltaY)
            to.int(modifiers)
        }
    }

    /** A key went down or up. The text is what it types, or empty. */
    @InternalKiteWebApi
    public class Key(public val isDown: Boolean, public val key: String, public val code: String, public val keyCode: Int, public val modifiers: Int, public val isRepeat: Boolean, public val text: String) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(10)
            to.flag(isDown)
            to.text(key)
            to.text(code)
            to.int(keyCode)
            to.int(modifiers)
            to.flag(isRepeat)
            to.text(text)
        }
    }

    /** Text from an input method. While composing it replaces what was composed before. */
    @InternalKiteWebApi
    public class Text(public val text: String, public val isComposing: Boolean, public val start: Int, public val end: Int) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(11)
            to.text(text)
            to.flag(isComposing)
            to.int(start)
            to.int(end)
        }
    }

    /** Copy, cut, paste, undo and the like. The text is the clipboard. */
    @InternalKiteWebApi
    public class Edit(public val command: String, public val text: String) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(12)
            to.text(command)
            to.text(text)
        }
    }

    /** A screen reader uses what Reading told: click, focus, value with a number, or text for a whole field. */
    @InternalKiteWebApi
    public class Act(public val id: Int, public val kind: String, public val text: String) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(13)
            to.int(id)
            to.text(kind)
            to.text(text)
        }
    }

    /** The host has scrolled a box. The page takes the position over. */
    @InternalKiteWebApi
    public class Scroll(public val node: Int, public val x: Float, public val y: Float) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(14)
            to.int(node)
            to.float(x)
            to.float(y)
        }
    }

    /** The view got or lost the focus. */
    @InternalKiteWebApi
    public class Focus(public val isFocused: Boolean) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(15)
            to.flag(isFocused)
        }
    }

    /** The view is on the screen or not. */
    @InternalKiteWebApi
    public class Visible(public val isVisible: Boolean) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(16)
            to.flag(isVisible)
        }
    }

    /** Runs code in the page and answers with Evaluated. The address limits it to a page of that site. */
    @InternalKiteWebApi
    public class Evaluate(public val id: Int, public val code: String, public val address: String) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(17)
            to.int(id)
            to.text(code)
            to.text(address)
        }
    }

    /** Gives the page the function window.kite.name, which calls the app. */
    @InternalKiteWebApi
    public class Expose(public val name: String) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(18)
            to.text(name)
        }
    }

    /** The answer of the app. */
    @InternalKiteWebApi
    public class ExposedResult(public val id: Int, public val json: String?, public val error: String?) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(19)
            to.int(id)
            to.textOrNull(json)
            to.textOrNull(error)
        }
    }

    /** A message from the app for window.onmessage. */
    @InternalKiteWebApi
    public class Post(public val json: String, public val origin: String) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(20)
            to.text(json)
            to.text(origin)
        }
    }

    /** The whole content of localStorage (0) or sessionStorage (1) of an origin. */
    @InternalKiteWebApi
    public class Storage(public val area: Int, public val origin: String, public val entries: List<Pair<String, String>>) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(21)
            to.int(area)
            to.text(origin)
            to.pairs(entries)
        }
    }

    /** Another page of the origin changed localStorage. */
    @InternalKiteWebApi
    public class StorageChanged(public val origin: String, public val key: String?, public val value: String?, public val url: String) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(22)
            to.text(origin)
            to.textOrNull(key)
            to.textOrNull(value)
            to.text(url)
        }
    }

    /** What document.cookie of the page says now. */
    @InternalKiteWebApi
    public class Cookies(public val url: String, public val text: String) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(23)
            to.text(url)
            to.text(text)
        }
    }

    /** A WebSocket is open. */
    @InternalKiteWebApi
    public class SocketOpen(public val id: Int, public val protocol: String, public val extensions: String) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(24)
            to.int(id)
            to.text(protocol)
            to.text(extensions)
        }
    }

    /** A message of a WebSocket. */
    @InternalKiteWebApi
    public class SocketMessage(public val id: Int, public val text: String?, public val bytes: ByteArray?) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(25)
            to.int(id)
            to.textOrNull(text)
            to.flag(bytes != null); if (bytes != null) to.bytes(bytes)
        }
    }

    /** A WebSocket has closed. */
    @InternalKiteWebApi
    public class SocketClosed(public val id: Int, public val code: Int, public val reason: String, public val wasClean: Boolean) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(26)
            to.int(id)
            to.int(code)
            to.text(reason)
            to.flag(wasClean)
        }
    }

    /** Goes to an entry of the history of this document. */
    @InternalKiteWebApi
    public class Traverse(public val state: Int) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(27)
            to.int(state)
        }
    }

    /** Scrolls the window as soon as the page is large enough, for a return to an earlier entry. */
    @InternalKiteWebApi
    public class GoTo(public val x: Float, public val y: Float) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(28)
            to.float(x)
            to.float(y)
        }
    }

    /** The app fills the places of the elements that match one of these selectors. */
    @InternalKiteWebApi
    public class Elements(public val selectors: List<String>) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(29)
            to.texts(selectors)
        }
    }

    /** The size that a composable in the page would like to have, in CSS pixels. */
    @InternalKiteWebApi
    public class Slot(public val id: Int, public val width: Float, public val height: Float) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(30)
            to.int(id)
            to.float(width)
            to.float(height)
        }
    }

    /** Asks for a picture of the page at that width. A width or a height of 0 is that of the page. */
    @InternalKiteWebApi
    public class Snapshot(public val id: Int, public val width: Float, public val height: Float, public val scale: Float) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(31)
            to.int(id)
            to.float(width)
            to.float(height)
            to.float(scale)
        }
    }

    /** A file that a person chose, or other data the page asked for. */
    @InternalKiteWebApi
    public class Bytes(public val id: Int, public val name: String, public val kind: String, public val bytes: ByteArray) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(32)
            to.int(id)
            to.text(name)
            to.text(kind)
            to.bytes(bytes)
        }
    }

    /** All files that belong to the request are there. */
    @InternalKiteWebApi
    public class Ended(public val id: Int) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(33)
            to.int(id)
        }
    }

    /** A worker of the page says something, or in a worker the page that made it, which has the number 0. Pages that share a worker have numbers below 0. */
    @InternalKiteWebApi
    public class Worker(public val id: Int, public val kind: String, public val text: String, public val bytes: ByteArray?) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(34)
            to.int(id)
            to.text(kind)
            to.text(text)
            to.flag(bytes != null); if (bytes != null) to.bytes(bytes)
        }
    }

    /** A message for the BroadcastChannels of that name. */
    @InternalKiteWebApi
    public class Broadcast(public val origin: String, public val name: String, public val text: String, public val bytes: ByteArray?) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(35)
            to.text(origin)
            to.text(name)
            to.text(text)
            to.flag(bytes != null); if (bytes != null) to.bytes(bytes)
        }
    }

    /** An answer of a database of the origin, or news about one. */
    @InternalKiteWebApi
    public class Database(public val id: Int, public val kind: String, public val words: List<String>, public val bytes: ByteArray?) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(36)
            to.int(id)
            to.text(kind)
            to.texts(words)
            to.flag(bytes != null); if (bytes != null) to.bytes(bytes)
        }
    }

    /** News of a video or a sound that plays in the host half. */
    @InternalKiteWebApi
    public class Media(public val id: Int, public val event: String, public val numbers: List<String>) : ToPage {
        override fun encode(to: ByteWriter) {
            to.byte(37)
            to.int(id)
            to.text(event)
            to.texts(numbers)
        }
    }

    @InternalKiteWebApi
    public companion object {
        /** Reads one message. Throws [ProtocolException] for anything else. */
        public fun decode(bytes: ByteArray): ToPage {
            val from = ByteReader(bytes)
            val message = when (val number = from.byte()) {
                0 -> Open(from.text(), from.textOrNull(), from.text(), from.text(), from.flag(), from.text())
                1 -> Close()
                2 -> ResponseStart(from.int(), from.text(), from.int(), from.text(), from.pairs(), from.text())
                3 -> ResponseData(from.int(), from.bytes())
                4 -> ResponseEnd(from.int(), from.textOrNull())
                5 -> Viewport(from.float(), from.float(), from.float(), from.float(), from.float(), from.text())
                6 -> Visual(from.float(), from.float(), from.float(), from.float(), from.float())
                7 -> Frame(from.double())
                8 -> Pointer(from.text(), from.int(), from.text(), from.float(), from.float(), from.int(), from.int(), from.float(), from.int(), from.int())
                9 -> Wheel(from.float(), from.float(), from.float(), from.float(), from.int())
                10 -> Key(from.flag(), from.text(), from.text(), from.int(), from.int(), from.flag(), from.text())
                11 -> Text(from.text(), from.flag(), from.int(), from.int())
                12 -> Edit(from.text(), from.text())
                13 -> Act(from.int(), from.text(), from.text())
                14 -> Scroll(from.int(), from.float(), from.float())
                15 -> Focus(from.flag())
                16 -> Visible(from.flag())
                17 -> Evaluate(from.int(), from.text(), from.text())
                18 -> Expose(from.text())
                19 -> ExposedResult(from.int(), from.textOrNull(), from.textOrNull())
                20 -> Post(from.text(), from.text())
                21 -> Storage(from.int(), from.text(), from.pairs())
                22 -> StorageChanged(from.text(), from.textOrNull(), from.textOrNull(), from.text())
                23 -> Cookies(from.text(), from.text())
                24 -> SocketOpen(from.int(), from.text(), from.text())
                25 -> SocketMessage(from.int(), from.textOrNull(), (if (from.flag()) from.bytes() else null))
                26 -> SocketClosed(from.int(), from.int(), from.text(), from.flag())
                27 -> Traverse(from.int())
                28 -> GoTo(from.float(), from.float())
                29 -> Elements(from.texts())
                30 -> Slot(from.int(), from.float(), from.float())
                31 -> Snapshot(from.int(), from.float(), from.float(), from.float())
                32 -> Bytes(from.int(), from.text(), from.text(), from.bytes())
                33 -> Ended(from.int())
                34 -> Worker(from.int(), from.text(), from.text(), (if (from.flag()) from.bytes() else null))
                35 -> Broadcast(from.text(), from.text(), from.text(), (if (from.flag()) from.bytes() else null))
                36 -> Database(from.int(), from.text(), from.texts(), (if (from.flag()) from.bytes() else null))
                37 -> Media(from.int(), from.text(), from.texts())
                else -> throw ProtocolException("no message $number")
            }
            if (!from.isAtEnd) throw ProtocolException("a message is too long")
            return message
        }
    }
}

/** What a page tells the host half. */
@InternalKiteWebApi
public sealed interface FromPage : Message {

    /** Asks for an address. The rules are lines: what the content security policies say about redirects, and with I in front the hashes that the answer has to have. */
    @InternalKiteWebApi
    public class Request(public val id: Int, public val method: String, public val url: String, public val headers: List<Pair<String, String>>, public val body: ByteArray?, public val destination: String, public val mode: String, public val credentials: String, public val cache: String, public val redirect: String, public val referrer: String, public val origin: String, public val rules: String) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(0)
            to.int(id)
            to.text(method)
            to.text(url)
            to.pairs(headers)
            to.flag(body != null); if (body != null) to.bytes(body)
            to.text(destination)
            to.text(mode)
            to.text(credentials)
            to.text(cache)
            to.text(redirect)
            to.text(referrer)
            to.text(origin)
            to.text(rules)
        }
    }

    /** The page does not want the answer any more. */
    @InternalKiteWebApi
    public class Cancel(public val id: Int) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(1)
            to.int(id)
        }
    }

    /** A new picture as the bytes of a SceneFrame. */
    @InternalKiteWebApi
    public class Paint(public val list: ByteArray) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(2)
            to.bytes(list)
        }
    }

    /** Letters that the next picture needs: a count, and for each its number and its outline with up as positive. */
    @InternalKiteWebApi
    public class Outlines(public val font: Int, public val em: Float, public val list: ByteArray) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(3)
            to.int(font)
            to.float(em)
            to.bytes(list)
        }
    }

    /** A bitmap that the next picture needs: blue, green, red and alpha for each pixel, with the alpha multiplied in. */
    @InternalKiteWebApi
    public class Pixels(public val id: Int, public val columns: Int, public val rows: Int, public val pixels: ByteArray) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(4)
            to.int(id)
            to.int(columns)
            to.int(rows)
            to.bytes(pixels)
        }
    }

    /** Bitmaps that no picture needs any more, as numbers with commas. */
    @InternalKiteWebApi
    public class Forget(public val pictures: String) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(5)
            to.text(pictures)
        }
    }

    /** Whether a script wants the finger for itself. It answers each touch that goes down or moves, until a script takes it. The wheel has the number -1. */
    @InternalKiteWebApi
    public class Touched(public val id: Int, public val isTaken: Boolean) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(6)
            to.int(id)
            to.flag(isTaken)
        }
    }

    /** The Tab key went past the last field or before the first one. */
    @InternalKiteWebApi
    public class LeaveFocus(public val isForward: Boolean) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(7)
            to.flag(isForward)
        }
    }

    /** The text that is selected now, and in JSON the boxes around it: left, top, right and bottom of each line. */
    @InternalKiteWebApi
    public class Selected(public val text: String, public val boxes: String) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(8)
            to.text(text)
            to.text(boxes)
        }
    }

    /** What a screen reader reads: a list of elements with role, name, state and place. */
    @InternalKiteWebApi
    public class Reading(public val json: String) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(9)
            to.text(json)
        }
    }

    /** The page wants to draw, and asks for a Frame. */
    @InternalKiteWebApi
    public class WantFrame : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(10)
        }
    }

    /** The page has something to do at that time, in milliseconds since it began. */
    @InternalKiteWebApi
    public class Wake(public val time: Double) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(11)
            to.double(time)
        }
    }

    /** The title changed. */
    @InternalKiteWebApi
    public class Title(public val text: String) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(12)
            to.text(text)
        }
    }

    /** The address of the icon changed. */
    @InternalKiteWebApi
    public class Icon(public val url: String) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(13)
            to.text(url)
        }
    }

    /** What the viewport tag of the page says, or null without one. It comes before the first picture and after each change. */
    @InternalKiteWebApi
    public class ViewportTag(public val content: String?) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(14)
            to.textOrNull(content)
        }
    }

    /** The page changed its own address, by a fragment or by history.pushState. */
    @InternalKiteWebApi
    public class Address(public val url: String, public val index: Int, public val length: Int, public val isNew: Boolean) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(15)
            to.text(url)
            to.int(index)
            to.int(length)
            to.flag(isNew)
        }
    }

    /** 0 the page began to load, 1 the tree is complete, 2 everything has loaded. */
    @InternalKiteWebApi
    public class Loading(public val state: Int) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(16)
            to.int(state)
        }
    }

    /** The size of the whole page. */
    @InternalKiteWebApi
    public class ContentSize(public val width: Float, public val height: Float) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(17)
            to.float(width)
            to.float(height)
        }
    }

    /** The page wants to go to another address. */
    @InternalKiteWebApi
    public class Navigate(public val url: String, public val target: String, public val method: String, public val body: ByteArray?, public val contentType: String, public val isReplacing: Boolean, public val byPerson: Boolean, public val referrer: String) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(18)
            to.text(url)
            to.text(target)
            to.text(method)
            to.flag(body != null); if (body != null) to.bytes(body)
            to.text(contentType)
            to.flag(isReplacing)
            to.flag(byPerson)
            to.text(referrer)
        }
    }

    /** history.back and its relatives, beyond the entries of this document. */
    @InternalKiteWebApi
    public class Traverse(public val delta: Int) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(19)
            to.int(delta)
        }
    }

    /** window.open, or a link for a new tab. The link is the number under which the page talks to that window with Worker messages, or 0. In the window itself, the number of its opener is 0. */
    @InternalKiteWebApi
    public class OpenWindow(public val url: String, public val name: String, public val features: String, public val link: Int) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(20)
            to.text(url)
            to.text(name)
            to.text(features)
            to.int(link)
        }
    }

    /** window.close. */
    @InternalKiteWebApi
    public class CloseWindow : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(21)
        }
    }

    /** A line for the console. */
    @InternalKiteWebApi
    public class Console(public val level: String, public val text: String, public val url: String, public val line: Int) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(22)
            to.text(level)
            to.text(text)
            to.text(url)
            to.int(line)
        }
    }

    /** An error that no script caught. */
    @InternalKiteWebApi
    public class Uncaught(public val message: String, public val url: String, public val line: Int, public val stack: String) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(23)
            to.text(message)
            to.text(url)
            to.int(line)
            to.text(stack)
        }
    }

    /** The answer to Evaluate. */
    @InternalKiteWebApi
    public class Evaluated(public val id: Int, public val json: String?, public val error: String?) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(24)
            to.int(id)
            to.textOrNull(json)
            to.textOrNull(error)
        }
    }

    /** A script called a function that the app exposes. */
    @InternalKiteWebApi
    public class Call(public val id: Int, public val name: String, public val json: String) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(25)
            to.int(id)
            to.text(name)
            to.text(json)
        }
    }

    /** kite.postMessage. */
    @InternalKiteWebApi
    public class Post(public val json: String) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(26)
            to.text(json)
        }
    }

    /** A change of localStorage or sessionStorage. No key clears everything, no value removes the key. */
    @InternalKiteWebApi
    public class StorageWrite(public val area: Int, public val origin: String, public val key: String?, public val value: String?) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(27)
            to.int(area)
            to.text(origin)
            to.textOrNull(key)
            to.textOrNull(value)
        }
    }

    /** document.cookie = text. */
    @InternalKiteWebApi
    public class CookieWrite(public val url: String, public val text: String) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(28)
            to.text(url)
            to.text(text)
        }
    }

    /** Opens a WebSocket. */
    @InternalKiteWebApi
    public class SocketConnect(public val id: Int, public val url: String, public val protocols: String, public val origin: String) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(29)
            to.int(id)
            to.text(url)
            to.text(protocols)
            to.text(origin)
        }
    }

    /** Sends on a WebSocket. */
    @InternalKiteWebApi
    public class SocketSend(public val id: Int, public val text: String?, public val bytes: ByteArray?) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(30)
            to.int(id)
            to.textOrNull(text)
            to.flag(bytes != null); if (bytes != null) to.bytes(bytes)
        }
    }

    /** Closes a WebSocket. */
    @InternalKiteWebApi
    public class SocketClose(public val id: Int, public val code: Int, public val reason: String) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(31)
            to.int(id)
            to.int(code)
            to.text(reason)
        }
    }

    /** The pointer should look like this. */
    @InternalKiteWebApi
    public class Cursor(public val name: String) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(32)
            to.text(name)
        }
    }

    /** A field has the focus or not: its keyboard, its place, its text and selection. */
    @InternalKiteWebApi
    public class Input(public val isActive: Boolean, public val kind: String, public val hint: String, public val x: Float, public val y: Float, public val width: Float, public val height: Float, public val text: String, public val start: Int, public val end: Int) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(33)
            to.flag(isActive)
            to.text(kind)
            to.text(hint)
            to.float(x)
            to.float(y)
            to.float(width)
            to.float(height)
            to.text(text)
            to.int(start)
            to.int(end)
        }
    }

    /** The page put something on the clipboard. */
    @InternalKiteWebApi
    public class Clipboard(public val text: String, public val html: String) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(34)
            to.text(text)
            to.text(html)
        }
    }

    /** A person pressed the keys to paste. The answer is an Edit with the clipboard. */
    @InternalKiteWebApi
    public class WantPaste : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(35)
        }
    }

    /** The elements whose places the app fills, as a list of pairs: the number of the place in the picture, and the number of the selector. A video or a sound has -1 as its selector, and then its own number, whether it has a picture, whether it shows controls, and its object-fit. */
    @InternalKiteWebApi
    public class Slots(public val json: String) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(36)
            to.text(json)
        }
    }

    /** Asks a person for a file, a date, a color or an entry of a list. */
    @InternalKiteWebApi
    public class Picker(public val id: Int, public val kind: String, public val accept: String, public val value: String, public val options: String, public val isMultiple: Boolean) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(37)
            to.int(id)
            to.text(kind)
            to.text(accept)
            to.text(value)
            to.text(options)
            to.flag(isMultiple)
        }
    }

    /** A long press or the right button, and what is there: the addresses of a link and a picture, and the selected text. */
    @InternalKiteWebApi
    public class Menu(public val x: Float, public val y: Float, public val link: String, public val picture: String, public val text: String, public val isEditable: Boolean) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(38)
            to.float(x)
            to.float(y)
            to.text(link)
            to.text(picture)
            to.text(text)
            to.flag(isEditable)
        }
    }

    /** A person wants to keep a file. */
    @InternalKiteWebApi
    public class Download(public val url: String, public val name: String, public val bytes: ByteArray?) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(39)
            to.text(url)
            to.text(name)
            to.flag(bytes != null); if (bytes != null) to.bytes(bytes)
        }
    }

    /** The page wants the whole screen or gives it back. */
    @InternalKiteWebApi
    public class Fullscreen(public val isOn: Boolean) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(40)
            to.flag(isOn)
        }
    }

    /** The answer to Snapshot, empty when there is nothing to draw. */
    @InternalKiteWebApi
    public class Snapshot(public val id: Int, public val png: ByteArray, public val width: Int, public val height: Int) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(41)
            to.int(id)
            to.bytes(png)
            to.int(width)
            to.int(height)
        }
    }

    /** The script engine ended, and the page stands still. */
    @InternalKiteWebApi
    public class ScriptsEnded(public val reason: String) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(42)
            to.text(reason)
        }
    }

    /** The page asked for something that KiteWeb does not have. */
    @InternalKiteWebApi
    public class Feature(public val name: String) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(43)
            to.text(name)
        }
    }

    /** Starts or ends a worker, or tells it something. In a worker the number 0 is the page that made it. */
    @InternalKiteWebApi
    public class Worker(public val id: Int, public val kind: String, public val text: String, public val bytes: ByteArray?) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(44)
            to.int(id)
            to.text(kind)
            to.text(text)
            to.flag(bytes != null); if (bytes != null) to.bytes(bytes)
        }
    }

    /** A message of a BroadcastChannel for the other pages and workers of the origin. */
    @InternalKiteWebApi
    public class Broadcast(public val origin: String, public val name: String, public val text: String, public val bytes: ByteArray?) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(45)
            to.text(origin)
            to.text(name)
            to.text(text)
            to.flag(bytes != null); if (bytes != null) to.bytes(bytes)
        }
    }

    /** What a script asks of the databases of its origin. */
    @InternalKiteWebApi
    public class Database(public val id: Int, public val kind: String, public val words: List<String>, public val bytes: ByteArray?) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(46)
            to.int(id)
            to.text(kind)
            to.texts(words)
            to.flag(bytes != null); if (bytes != null) to.bytes(bytes)
        }
    }

    /** Opens, moves or ends a video or a sound, which plays in the host half. */
    @InternalKiteWebApi
    public class Media(public val id: Int, public val command: String, public val text: String, public val number: Double, public val bytes: ByteArray?) : FromPage {
        override fun encode(to: ByteWriter) {
            to.byte(47)
            to.int(id)
            to.text(command)
            to.text(text)
            to.double(number)
            to.flag(bytes != null); if (bytes != null) to.bytes(bytes)
        }
    }

    @InternalKiteWebApi
    public companion object {
        /** Reads one message. Throws [ProtocolException] for anything else. */
        public fun decode(bytes: ByteArray): FromPage {
            val from = ByteReader(bytes)
            val message = when (val number = from.byte()) {
                0 -> Request(from.int(), from.text(), from.text(), from.pairs(), (if (from.flag()) from.bytes() else null), from.text(), from.text(), from.text(), from.text(), from.text(), from.text(), from.text(), from.text())
                1 -> Cancel(from.int())
                2 -> Paint(from.bytes())
                3 -> Outlines(from.int(), from.float(), from.bytes())
                4 -> Pixels(from.int(), from.int(), from.int(), from.bytes())
                5 -> Forget(from.text())
                6 -> Touched(from.int(), from.flag())
                7 -> LeaveFocus(from.flag())
                8 -> Selected(from.text(), from.text())
                9 -> Reading(from.text())
                10 -> WantFrame()
                11 -> Wake(from.double())
                12 -> Title(from.text())
                13 -> Icon(from.text())
                14 -> ViewportTag(from.textOrNull())
                15 -> Address(from.text(), from.int(), from.int(), from.flag())
                16 -> Loading(from.int())
                17 -> ContentSize(from.float(), from.float())
                18 -> Navigate(from.text(), from.text(), from.text(), (if (from.flag()) from.bytes() else null), from.text(), from.flag(), from.flag(), from.text())
                19 -> Traverse(from.int())
                20 -> OpenWindow(from.text(), from.text(), from.text(), from.int())
                21 -> CloseWindow()
                22 -> Console(from.text(), from.text(), from.text(), from.int())
                23 -> Uncaught(from.text(), from.text(), from.int(), from.text())
                24 -> Evaluated(from.int(), from.textOrNull(), from.textOrNull())
                25 -> Call(from.int(), from.text(), from.text())
                26 -> Post(from.text())
                27 -> StorageWrite(from.int(), from.text(), from.textOrNull(), from.textOrNull())
                28 -> CookieWrite(from.text(), from.text())
                29 -> SocketConnect(from.int(), from.text(), from.text(), from.text())
                30 -> SocketSend(from.int(), from.textOrNull(), (if (from.flag()) from.bytes() else null))
                31 -> SocketClose(from.int(), from.int(), from.text())
                32 -> Cursor(from.text())
                33 -> Input(from.flag(), from.text(), from.text(), from.float(), from.float(), from.float(), from.float(), from.text(), from.int(), from.int())
                34 -> Clipboard(from.text(), from.text())
                35 -> WantPaste()
                36 -> Slots(from.text())
                37 -> Picker(from.int(), from.text(), from.text(), from.text(), from.text(), from.flag())
                38 -> Menu(from.float(), from.float(), from.text(), from.text(), from.text(), from.flag())
                39 -> Download(from.text(), from.text(), (if (from.flag()) from.bytes() else null))
                40 -> Fullscreen(from.flag())
                41 -> Snapshot(from.int(), from.bytes(), from.int(), from.int())
                42 -> ScriptsEnded(from.text())
                43 -> Feature(from.text())
                44 -> Worker(from.int(), from.text(), from.text(), (if (from.flag()) from.bytes() else null))
                45 -> Broadcast(from.text(), from.text(), from.text(), (if (from.flag()) from.bytes() else null))
                46 -> Database(from.int(), from.text(), from.texts(), (if (from.flag()) from.bytes() else null))
                47 -> Media(from.int(), from.text(), from.text(), from.double(), (if (from.flag()) from.bytes() else null))
                else -> throw ProtocolException("no message $number")
            }
            if (!from.isAtEnd) throw ProtocolException("a message is too long")
            return message
        }
    }
}

/** What a page asks while it waits. */
@InternalKiteWebApi
public sealed interface Question : Message {

    /** alert, confirm, prompt and beforeunload. */
    @InternalKiteWebApi
    public class Dialog(public val kind: String, public val text: String, public val value: String) : Question {
        override fun encode(to: ByteWriter) {
            to.byte(0)
            to.text(kind)
            to.text(text)
            to.text(value)
        }
    }

    /** An XMLHttpRequest that is not asynchronous, or a script that a worker imports. */
    @InternalKiteWebApi
    public class Fetch(public val method: String, public val url: String, public val headers: List<Pair<String, String>>, public val body: ByteArray?, public val mode: String, public val destination: String, public val origin: String, public val rules: String) : Question {
        override fun encode(to: ByteWriter) {
            to.byte(1)
            to.text(method)
            to.text(url)
            to.pairs(headers)
            to.flag(body != null); if (body != null) to.bytes(body)
            to.text(mode)
            to.text(destination)
            to.text(origin)
            to.text(rules)
        }
    }

    /** Reads document.cookie. */
    @InternalKiteWebApi
    public class Cookie(public val url: String) : Question {
        override fun encode(to: ByteWriter) {
            to.byte(2)
            to.text(url)
        }
    }

    @InternalKiteWebApi
    public companion object {
        /** Reads one message. Throws [ProtocolException] for anything else. */
        public fun decode(bytes: ByteArray): Question {
            val from = ByteReader(bytes)
            val message = when (val number = from.byte()) {
                0 -> Dialog(from.text(), from.text(), from.text())
                1 -> Fetch(from.text(), from.text(), from.pairs(), (if (from.flag()) from.bytes() else null), from.text(), from.text(), from.text(), from.text())
                2 -> Cookie(from.text())
                else -> throw ProtocolException("no message $number")
            }
            if (!from.isAtEnd) throw ProtocolException("a message is too long")
            return message
        }
    }
}

/** The answers to questions. */
@InternalKiteWebApi
public sealed interface Answer : Message {

    /** What the person entered, or null for no. */
    @InternalKiteWebApi
    public class Text(public val text: String?) : Answer {
        override fun encode(to: ByteWriter) {
            to.byte(0)
            to.textOrNull(text)
        }
    }

    /** The answer to Fetch. */
    @InternalKiteWebApi
    public class Response(public val url: String, public val status: Int, public val statusText: String, public val headers: List<Pair<String, String>>, public val body: ByteArray, public val error: String?) : Answer {
        override fun encode(to: ByteWriter) {
            to.byte(1)
            to.text(url)
            to.int(status)
            to.text(statusText)
            to.pairs(headers)
            to.bytes(body)
            to.textOrNull(error)
        }
    }

    @InternalKiteWebApi
    public companion object {
        /** Reads one message. Throws [ProtocolException] for anything else. */
        public fun decode(bytes: ByteArray): Answer {
            val from = ByteReader(bytes)
            val message = when (val number = from.byte()) {
                0 -> Text(from.textOrNull())
                1 -> Response(from.text(), from.int(), from.text(), from.pairs(), from.bytes(), from.textOrNull())
                else -> throw ProtocolException("no message $number")
            }
            if (!from.isAtEnd) throw ProtocolException("a message is too long")
            return message
        }
    }
}
