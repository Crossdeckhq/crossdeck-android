package com.crossdeck

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Tap autocapture must record the view under the finger, not the
 * deepest clickable view anywhere in the window.
 */
class TapHitTestTest {

    private class Node(
        val name: String,
        val bounds: TapBounds,
        val target: Boolean = false,
        val visible: Boolean = true,
        val kids: List<Node> = emptyList(),
    )

    private fun hit(root: Node, x: Int, y: Int, maxDepth: Int = 16): String? =
        hitTestTapTarget(
            root = root,
            x = x,
            y = y,
            isVisible = { it.visible },
            bounds = { it.bounds },
            children = { it.kids },
            isTarget = { it.target },
            maxDepth = maxDepth,
        )?.name

    // A screen with a shallow button on the left and a deeply nested
    // clickable card on the right.
    private val screen = Node(
        "decor", TapBounds(0, 0, 1000, 2000),
        kids = listOf(
            Node("leftButton", TapBounds(0, 0, 400, 200), target = true),
            Node(
                "rightColumn", TapBounds(500, 0, 500, 2000),
                kids = listOf(
                    Node(
                        "card", TapBounds(500, 0, 500, 600), target = true,
                        kids = listOf(
                            Node(
                                "inner", TapBounds(500, 0, 500, 300),
                                kids = listOf(Node("deepIcon", TapBounds(900, 0, 100, 100), target = true)),
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun `tap on a shallow button records that button, not a deeper view elsewhere`() {
        assertEquals("leftButton", hit(screen, 100, 100))
    }

    @Test
    fun `tap records the deepest target under the point`() {
        assertEquals("deepIcon", hit(screen, 950, 50))
    }

    @Test
    fun `tap on a non-target child falls back to the nearest target ancestor`() {
        assertEquals("card", hit(screen, 600, 200))
    }

    @Test
    fun `tap on empty space records nothing`() {
        assertNull(hit(screen, 450, 1500))
    }

    @Test
    fun `overlapping siblings - the last drawn (topmost) wins`() {
        val root = Node(
            "root", TapBounds(0, 0, 100, 100),
            kids = listOf(
                Node("below", TapBounds(0, 0, 100, 100), target = true),
                Node("above", TapBounds(0, 0, 100, 100), target = true),
            ),
        )
        assertEquals("above", hit(root, 50, 50))
    }

    @Test
    fun `invisible views are skipped`() {
        val root = Node(
            "root", TapBounds(0, 0, 100, 100), target = true,
            kids = listOf(Node("hidden", TapBounds(0, 0, 100, 100), target = true, visible = false)),
        )
        assertEquals("root", hit(root, 50, 50))
    }

    @Test
    fun `bounds are half-open`() {
        val b = TapBounds(10, 20, 30, 40)
        assertEquals(true, b.contains(10, 20))
        assertEquals(false, b.contains(40, 20))
        assertEquals(false, b.contains(10, 60))
    }

    @Test
    fun `walk is depth-capped`() {
        var node = Node("leaf", TapBounds(0, 0, 10, 10), target = true)
        repeat(20) { i -> node = Node("n$i", TapBounds(0, 0, 10, 10), kids = listOf(node)) }
        assertNull(hit(node, 5, 5, maxDepth = 16))
        assertEquals("leaf", hit(node, 5, 5, maxDepth = 32))
    }
}
