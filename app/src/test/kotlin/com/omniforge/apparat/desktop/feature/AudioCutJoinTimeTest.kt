package com.omniforge.apparat.desktop.feature

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AudioCutJoinTimeTest {
    @Test
    fun parsesSecondsMinutesAndHours() {
        assertEquals(83.5, parseTime("83.5"))
        assertEquals(83.0, parseTime(" 1:23 "))
        assertEquals(83.5, parseTime("1:23.5"))
        assertEquals(3723.0, parseTime("1:02:03"))
        assertEquals(0.0, parseTime("0:00"))
    }

    @Test
    fun rejectsWhatIsNotATime() {
        for (bad in listOf("", "abc", "1:", ":30", "1:60", "1.5:00", "-3", "1:2:3:4")) assertNull(parseTime(bad), bad)
    }

    @Test
    fun formatsShortAndLongTimes() {
        assertEquals("0:05", formatTime(5.0))
        assertEquals("1:23.5", formatTime(83.5))
        assertEquals("1:02:03", formatTime(3723.0))
        assertEquals(formatTime(83.5), formatTime(parseTime(formatTime(83.5))!!))
    }
}
