package io.github.yuroyami.kiteweb.base

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TreeLoopTest {
    private class Node(val child: Node?)

    private fun chain(levels: Int): Node {
        var node = Node(null)
        repeat(levels - 1) { node = Node(node) }
        return node
    }

    private suspend fun TreeLoop.count(node: Node): Int {
        checkpoint()
        val child = node.child ?: return 1
        return 1 + nest { count(child) }
    }

    @Test
    fun walksADeepTree() = assertEquals(200_000, TreeLoop.run { count(chain(200_000)) })

    @Test
    fun pausesAndGoesOn() {
        val root = chain(10_000)
        val task = TreeLoop.task { count(root) }
        var steps = 0
        var slices = 0
        while (!task.advance { ++steps % 100 == 0 }) slices++
        assertTrue(task.isDone)
        assertEquals(10_000, task.finish())
        assertEquals(100, slices)
    }

    @Test
    fun anUnfinishedTaskIsNotDone() {
        val task = TreeLoop.task { count(chain(10)) }
        assertFalse(task.advance { true })
        assertFalse(task.isDone)
    }

    private suspend fun TreeLoop.fail(level: Int): Int = if (level == 0) error("deep") else nest { fail(level - 1) }

    @Test
    fun anErrorFromTheDepthsReachesTheCaller() {
        assertFailsWith<IllegalStateException> { TreeLoop.run { fail(5_000) } }
    }
}
