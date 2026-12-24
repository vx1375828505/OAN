package com.ai.assistance.quro.ui.novel

import com.ai.assistance.quro.ui.scheduled.pickerDayUtc
import com.ai.assistance.quro.ui.scheduled.startOfLocalDay
import java.util.Calendar
import org.junit.Assert.*
import org.junit.Test

class NativeInteractionTest {
    @Test fun filterHandlesBlankMixedScriptAndLiteralQueries() {
        assertTrue(matchesTitle("第一卷 · OAO", " oao "))
        assertTrue(matchesTitle("第[二]章", "[二]"))
        assertTrue(matchesTitle("无题", "  "))
        assertFalse(matchesTitle("上册", "下册"))
    }

    @Test fun selectedDayRoundTripsThroughUtcCalendar() {
        for (month in listOf(Calendar.JANUARY, Calendar.MARCH, Calendar.DECEMBER)) {
            val midnight = Calendar.getInstance().apply {
                clear()
                set(2026, month, 8)
            }.timeInMillis
            assertEquals(midnight, startOfLocalDay(pickerDayUtc(midnight)))
        }
    }
}
