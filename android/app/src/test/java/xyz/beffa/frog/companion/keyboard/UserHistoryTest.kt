package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserHistoryTest {
    @Test fun keepsHowTheWordIsWritten() {
        val h = UserHistory()
        h.learn("iPhone", null)
        h.learn("Tillo", "hi")
        assertEquals("iPhone", h.word("iphone")?.display)
        assertEquals("Tillo", h.word("tillo")?.display)
        // A capital that only starts the sentence is not the word's spelling.
        h.learn("Pizza", null, sentenceStart = true)
        assertEquals("pizza", h.word("pizza")?.display)
        h.learn("Tillo", null, sentenceStart = true)
        assertEquals("Tillo", h.word("tillo")?.display)
    }

    @Test fun countsWordsAndPairs() {
        val h = UserHistory()
        h.learn("see", null)
        repeat(3) { h.learn("ya", "see") }
        h.learn("you", "see")
        assertEquals(3, h.count("ya"))
        assertEquals(3, h.pairCount("See", "ya"))
        assertEquals(4, h.followerTotal("see"))
        assertEquals(5, h.total)
        h.unlearn("ya", "see")
        assertEquals(2, h.count("ya"))
        assertEquals(2, h.pairCount("see", "ya"))
    }

    @Test fun ignoresNumbersAndTooLongWords() {
        val h = UserHistory()
        h.learn("b4", null)
        h.learn("x".repeat(UserHistory.MAX_LENGTH + 1), null)
        h.learn("", null)
        assertEquals(0, h.wordCount)
    }

    @Test fun blockedWordsStayBlockedUntilChosenAgain() {
        val h = UserHistory()
        repeat(2) { h.learn("frogger", "the") }
        h.block("Frogger")
        assertTrue(h.isBlocked("frogger"))
        assertEquals(0, h.count("frogger"))
        assertEquals(0, h.pairCount("the", "frogger"))
        h.learn("frogger", null) // a passive commit does not bring it back
        assertEquals(0, h.count("frogger"))
        h.learn("frogger", null, UserHistory.EXPLICIT) // tapping it does
        assertFalse(h.isBlocked("frogger"))
        assertEquals(UserHistory.EXPLICIT, h.count("frogger"))
    }

    /** [UserHistory.blocks], which the strip after a glide asks on the main thread, follows [UserHistory.isBlocked]. */
    @Test fun theSharedBlockedWordsFollowTheBlockedWords() {
        val h = UserHistory(maxBlocked = 2)
        h.block("Helo")
        assertTrue(h.blocks("helo"))
        assertTrue(h.blocks("HELO"))
        h.learn("helo", null, UserHistory.EXPLICIT)
        assertFalse(h.blocks("helo"))
        h.block("a1")
        h.block("b1")
        h.block("c1")
        assertFalse(h.isBlocked("a1"))
        assertFalse(h.blocks("a1"))
        assertTrue(h.blocks("c1"))
        val back = UserHistory.decode(h.encodeWords(), h.encodePairs(), h.encodeBlocked())
        assertTrue(back.blocks("b1"))
        back.clear()
        assertFalse(back.blocks("b1"))
    }

    @Test fun roundTripsAndReadsTheOldFormat() {
        val h = UserHistory()
        h.learn("Tillo", null, UserHistory.EXPLICIT)
        repeat(3) { h.learn("ya", "see") }
        h.block("teh")
        val back = UserHistory.decode(h.encodeWords(), h.encodePairs(), h.encodeBlocked())
        assertEquals("Tillo", back.word("tillo")?.display)
        assertEquals(UserHistory.EXPLICIT, back.count("tillo"))
        assertEquals(3, back.pairCount("see", "ya"))
        assertTrue(back.isBlocked("teh"))
        assertEquals(h.total, back.total)
        // Frog's earlier "word<TAB>count" lines.
        val old = UserHistory.decode("frogger\t3\nfrog\t2\nbroken line\n\t4")
        assertEquals(3, old.count("Frogger"))
        assertEquals("frog", old.word("frog")?.display)
        assertNull(old.word("broken line"))
        assertEquals(5, old.total)
    }

    @Test fun countsTwoWordContextsAndPicks() {
        val h = UserHistory()
        // "Can you send": "send" typed after "can you", at the sentence start.
        h.learn("send", "you", beforePrevious = "can")
        h.learn("you", "can", beforePrevious = UserHistory.SENTENCE_START)
        assertEquals(mapOf("send" to 1), h.followers("can", "you"))
        assertEquals(mapOf("you" to 1), h.followers(UserHistory.SENTENCE_START, "can"))
        assertEquals(1, h.pairCount("you", "send"))
        // A word picked from the strip counts more than one typed, in both contexts; the word itself once.
        h.learn("send", "you", beforePrevious = "Can", picked = true)
        assertEquals(1 + UserHistory.PICK, h.followers("can", "you")["send"])
        assertEquals(1 + UserHistory.PICK, h.pairCount("you", "send"))
        assertEquals(2, h.count("send"))
        // Undoing takes one use back from both.
        h.unlearn("send", "you", "can")
        assertEquals(UserHistory.PICK, h.followers("can", "you")["send"])
        assertEquals(UserHistory.PICK, h.pairCount("you", "send"))
        // Stored and read back with the rest.
        val back = UserHistory.decode(h.encodeWords(), h.encodePairs(), h.encodeBlocked())
        assertEquals(h.followers("can", "you"), back.followers("can", "you"))
        assertEquals(h.followers(UserHistory.SENTENCE_START, "can"), back.followers(UserHistory.SENTENCE_START, "can"))
    }

    @Test fun keepsWordsLeftAsTypedUntilRemovedOrReset() {
        val h = UserHistory()
        assertFalse(h.isKept("helo"))
        h.keep("Helo")
        assertTrue(h.isKept("helo"))
        // Keeping is not learning: the count comes from the learn that goes with it.
        assertEquals(0, h.count("helo"))
        h.keep("")
        h.keep("two words")
        assertEquals("helo", h.encodeKept())
        // Stored with the rest; an older store without kept words reads as none.
        val back = UserHistory.decode(h.encodeWords(), h.encodePairs(), h.encodeBlocked(), kept = h.encodeKept())
        assertTrue(back.isKept("HELO"))
        assertFalse(UserHistory.decode(h.encodeWords(), h.encodePairs(), h.encodeBlocked()).isKept("helo"))
        // "Remove suggestion" forgets it, and so does a reset.
        back.block("helo")
        assertFalse(back.isKept("helo"))
        h.clear()
        assertFalse(h.isKept("helo"))
        assertEquals("", h.encodeKept())
    }

    @Test fun keptWordsStayBounded() {
        val h = UserHistory(maxKept = 3)
        for (w in listOf("aa", "bb", "cc", "dd")) h.keep(w)
        assertFalse(h.isKept("aa"))
        assertTrue(listOf("bb", "cc", "dd").all(h::isKept))
        // Keeping a word again makes it the newest.
        h.keep("bb")
        h.keep("ee")
        assertTrue(h.isKept("bb"))
        assertFalse(h.isKept("cc"))
    }

    @Test fun staysBounded() {
        val h = UserHistory(maxWords = 100, maxPairs = 100)
        repeat(300) { h.learn("word${'a' + it % 26}${'a' + it / 26}", "w${'a' + it % 7}") }
        assertTrue(h.wordCount <= 100)
        assertTrue(h.encodePairs().lines().size <= 100)
    }
}
