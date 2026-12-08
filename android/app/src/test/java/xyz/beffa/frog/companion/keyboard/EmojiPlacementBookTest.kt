package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class EmojiPlacementBookTest {
    private val grid = 89.72f
    private val search = 63f

    @Test fun sizesRegisteredBeforeTheCatalogAreMeasuredWhenItArrives() {
        val book = EmojiPlacementBook<String>()
        assertNull(book.register(grid))
        assertNull(book.register(search))
        assertEquals(listOf(grid, search), book.onCatalog("cat"))
        // Already handed out: not measured again.
        assertNull(book.register(grid))
        assertNull(book.register(search))
    }

    @Test fun aSizeRegisteredAfterTheCatalogIsMeasuredAtOnce() {
        val book = EmojiPlacementBook<String>()
        assertEquals(emptyList<Float>(), book.onCatalog("cat"))
        assertEquals("cat", book.register(grid))
        assertNull(book.register(grid))
    }

    @Test fun aDuplicateRegisterIsMeasuredOnce() {
        val book = EmojiPlacementBook<String>()
        assertNull(book.register(grid))
        assertNull(book.register(grid))
        assertEquals(listOf(grid), book.onCatalog("cat"))
        assertNull(book.register(grid))
    }

    @Test fun aSecondCatalogMeasuresNothingAgain() {
        val book = EmojiPlacementBook<String>()
        book.register(grid)
        assertEquals(listOf(grid), book.onCatalog("cat"))
        assertEquals(emptyList<Float>(), book.onCatalog("cat2"))
        assertEquals("cat", book.register(search))
    }

    @Test fun emptySizesAreIgnored() {
        val book = EmojiPlacementBook<String>()
        book.onCatalog("cat")
        assertNull(book.register(0f))
        assertNull(book.register(-1f))
        assertNull(book.register(Float.NaN))
    }

    @Test fun racingRegistersAndTheCatalogMeasureEverySizeExactlyOnce() {
        repeat(200) {
            val book = EmojiPlacementBook<String>()
            val measured = Collections.synchronizedList(ArrayList<Float>())
            val pool = Executors.newFixedThreadPool(4)
            val go = CountDownLatch(1)
            val sizes = listOf(10f, 20f, 30f, 20f, 10f, 40f)
            for (s in sizes) pool.execute {
                go.await()
                if (book.register(s) != null) measured.add(s)
            }
            pool.execute {
                go.await()
                measured.addAll(book.onCatalog("cat"))
            }
            go.countDown()
            pool.shutdown()
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
            assertEquals(listOf(10f, 20f, 30f, 40f), measured.sorted())
        }
    }
}
