package io.github.yuroyami.kiteweb.protocol

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/** What a page sees of the host half. */
@InternalKiteWebApi
public interface PageHost {
    /** Tells the host something. It never waits. */
    public fun send(message: FromPage)

    /** Asks the host and waits. */
    public fun ask(question: Question): Answer
}

/** Turns each message into bytes and back, as between two processes. The tests run through it. */
@InternalKiteWebApi
public class BytePipe(private val host: PageHost) : PageHost {
    /** How many bytes went through. */
    public var bytes: Long = 0
        private set

    private fun count(b: ByteArray): ByteArray { bytes += b.size; return b }
    override fun send(message: FromPage) { host.send(FromPage.decode(count(message.toBytes()))) }
    override fun ask(question: Question): Answer = Answer.decode(count(host.ask(Question.decode(count(question.toBytes()))).toBytes()))

    /** The same for a message to the page. */
    public fun pass(message: ToPage): ToPage = ToPage.decode(count(message.toBytes()))
}
