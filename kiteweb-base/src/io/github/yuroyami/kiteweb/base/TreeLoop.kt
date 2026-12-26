package io.github.yuroyami.kiteweb.base

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.createCoroutineUnintercepted
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.coroutines.resume

/**
 * The one loop that every recursive walk of the engine runs on.
 *
 * The code reads like plain recursion, but a very deep tree cannot overflow the call stack: [nest] calls its block
 * directly for a few dozen levels, and then the block starts on an empty stack while the levels above it wait on
 * the heap. A walk can also pause between two boxes, with [checkpoint], and go on later.
 *
 * ```kotlin
 * suspend fun TreeLoop.count(node: Node): Int {
 *     var sum = 1
 *     for (child in node.children) sum += nest { count(child) }
 *     return sum
 * }
 * val nodes = TreeLoop.run { count(root) }
 * ```
 */
@InternalKiteWebApi
public class TreeLoop private constructor() {
    private var next: Continuation<Unit>? = null
    private var depth = 0
    private var paused = false
    private var result: Result<Any?>? = null

    /** Whether the walk should stop at the next [checkpoint]. Null when it never pauses. */
    private var shouldPause: (() -> Boolean)? = null

    /** Calls [block] one level deeper. */
    public suspend fun <T> nest(block: suspend () -> T): T {
        if (depth < DIRECT_LEVELS) {
            depth++
            val value = block()
            depth--
            return value
        }
        val outer = depth
        depth = 0
        val value = suspendCoroutineUninterceptedOrReturn { caller ->
            next = block.createCoroutineUnintercepted(caller)
            COROUTINE_SUSPENDED
        }
        depth = outer
        return value
    }

    /** A place where the walk may pause. It costs one check when it does not. */
    public suspend fun checkpoint() {
        val ask = shouldPause ?: return
        if (!ask()) return
        suspendCoroutineUninterceptedOrReturn { caller ->
            next = caller
            paused = true
            COROUTINE_SUSPENDED
        }
    }

    private fun drain() {
        while (true) {
            val step = next ?: return
            if (paused) return
            next = null
            step.resume(Unit)
        }
    }

    /** A walk that can stop at its checkpoints and go on later. */
    public class Task<R> internal constructor(private val loop: TreeLoop) {
        /** Whether the walk has ended. */
        public val isDone: Boolean get() = loop.result != null

        /** Goes on until the walk ends or [shouldPause] says yes at a checkpoint. True when the walk has ended. */
        public fun advance(shouldPause: (() -> Boolean)? = null): Boolean {
            if (isDone) return true
            loop.shouldPause = shouldPause
            loop.paused = false
            loop.drain()
            return isDone
        }

        /** Runs the walk to its end and returns its value, or throws what the walk threw. */
        public fun finish(): R {
            advance(null)
            @Suppress("UNCHECKED_CAST")
            return checkNotNull(loop.result) { "the walk waits for something outside its loop" }.getOrThrow() as R
        }
    }

    public companion object {
        /** How many levels run on the call stack before the walk moves to an empty one. */
        private const val DIRECT_LEVELS = 48

        /** Prepares a walk that has not started. */
        public fun <R> task(block: suspend TreeLoop.() -> R): Task<R> {
            val loop = TreeLoop()
            loop.next = block.createCoroutineUnintercepted(loop, object : Continuation<R> {
                override val context get() = EmptyCoroutineContext
                override fun resumeWith(result: Result<R>) {
                    loop.result = result
                }
            })
            return Task(loop)
        }

        /** Runs [block] to its end. */
        public fun <R> run(block: suspend TreeLoop.() -> R): R = task(block).finish()
    }
}
