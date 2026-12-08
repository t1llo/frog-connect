package xyz.beffa.frog.companion.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Settings → Open-source licences lists every notice the APK ships, and each one opens. */
class LicencesTest {
    private val assets = File("src/main/assets")

    @Test
    fun everyListedNoticeIsShipped() {
        for (notice in OpenSourceLicences.notices) {
            val file = File(assets, notice.asset)
            assertTrue("${notice.asset} is missing", file.isFile)
            assertTrue("${notice.asset} has no text", OpenSourceLicences.paragraphs(file.readText()).isNotEmpty())
        }
    }

    @Test
    fun everyShippedNoticeIsListed() {
        val shipped = assets.walkTopDown()
            .filter { it.isFile && (it.parentFile?.name == "licenses" || it.name == "NOTICE.txt") }
            .map { it.relativeTo(assets).invariantSeparatorsPath }
            .toSortedSet()
        assertEquals(shipped, OpenSourceLicences.notices.map { it.asset }.toSortedSet())
    }

    @Test
    fun theApacheLicenceGoesWithEveryApacheNotice() {
        for (notice in OpenSourceLicences.notices.filter { "Apache" in it.caption }) {
            val text = File(assets, notice.asset).readText()
            assertTrue(notice.asset, "TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION" in text)
        }
    }

    @Test
    fun paragraphsSplitAtBlankLinesAndKeepIndentation() {
        val text = "Title\r\n=====\r\n\r\n   1. Definitions.\n\n  \n      \"License\" shall mean\n      the terms.\n\n"
        assertEquals(
            listOf("Title\n=====", "   1. Definitions.", "      \"License\" shall mean\n      the terms."),
            OpenSourceLicences.paragraphs(text),
        )
    }
}
