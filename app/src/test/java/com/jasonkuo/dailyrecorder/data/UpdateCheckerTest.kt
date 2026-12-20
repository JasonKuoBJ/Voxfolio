package com.jasonkuo.dailyrecorder.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpdateCheckerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun isNewer_comparesSemverCorrectly() {
        assertTrue(UpdateChecker.isNewer("1.0.2", "1.0.1"))
        assertTrue(UpdateChecker.isNewer("v1.1.0", "1.0.9"))
        assertTrue(UpdateChecker.isNewer("2.0.0", "1.9.9"))
        assertTrue(UpdateChecker.isNewer("1.1", "1.0.5"))
        assertTrue(UpdateChecker.isNewer("1.0.1.1", "1.0.1"))

        assertFalse(UpdateChecker.isNewer("1.0.1", "1.0.1"))
        assertFalse(UpdateChecker.isNewer("v1.0.1", "1.0.1"))
        assertFalse(UpdateChecker.isNewer("1.0.0", "1.0.1"))
        assertFalse(UpdateChecker.isNewer("0.9.9", "1.0.0"))
    }

    @Test
    fun buildCandidateUrls_addsMirrorsForGithubUrls() {
        val url = "https://github.com/JasonKuoBJ/Voxfolio/releases/download/v1.0.2/Voxfolio-v1.0.2.apk"
        val routes = UpdateChecker.buildCandidateUrls(url)
        assertTrue(routes.size >= 2)
        assertEquals(url to false, routes.first())
        assertTrue(routes.drop(1).all { it.second && it.first.endsWith(url) })
    }

    @Test
    fun isValidApkFile_rejectsHtmlAndAcceptsZipHeader() {
        val html = tmp.newFile("error.apk").apply {
            writeBytes("<html>404 Not Found</html>".toByteArray())
        }
        assertFalse(UpdateChecker.isValidApkFile(html))

        val valid = tmp.newFile("valid.apk").apply {
            val bytes = ByteArray(150 * 1024)
            bytes[0] = 0x50
            bytes[1] = 0x4B
            bytes[2] = 0x03
            bytes[3] = 0x04
            writeBytes(bytes)
        }
        assertTrue(UpdateChecker.isValidApkFile(valid, expectedSize = 150 * 1024L))
        assertFalse(UpdateChecker.isValidApkFile(valid, expectedSize = 200 * 1024L))
    }

    @Test
    fun parseTagFromText_extractsVersionTag() {
        assertEquals(
            "v1.0.5",
            UpdateChecker.parseTagFromText("https://github.com/JasonKuoBJ/Voxfolio/releases/tag/v1.0.5"),
        )
        assertEquals(
            "v1.2.3",
            UpdateChecker.parseTagFromText("""<a href="/JasonKuoBJ/Voxfolio/releases/tag/v1.2.3">"""),
        )
        assertEquals(null, UpdateChecker.parseTagFromText("no release tag here"))
    }
}
