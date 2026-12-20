package com.jasonkuo.dailyrecorder.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {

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
}
