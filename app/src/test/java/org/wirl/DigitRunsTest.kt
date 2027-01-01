package org.wirl

import org.junit.Assert.assertEquals
import org.junit.Test

class DigitRunsTest {
    @Test fun aRowOfNumbersBecomesOneString() {
        assertEquals("My number is 4165551234.", DigitRuns.join("My number is 416-555-1234."))
        assertEquals("The code is 739201.", DigitRuns.join("The code is 7-3-9-2-0-1."))
        assertEquals("Call 4165551234 now", DigitRuns.join("Call 416 - 555 - 1234 now"))
        assertEquals("Ref 12345", DigitRuns.join("Ref 1\u20132\u20133\u20134\u20135"))
    }

    @Test fun rangesScoresDatesAndWordsAreLeftAlone() {
        assertEquals("Read pages 10-20.", DigitRuns.join("Read pages 10-20."))
        assertEquals("We won 3-2.", DigitRuns.join("We won 3-2."))
        assertEquals("Due 2026-12-01.", DigitRuns.join("Due 2026-12-01."))
        assertEquals("A well-known 3-year plan", DigitRuns.join("A well-known 3-year plan"))
        assertEquals("No numbers here.", DigitRuns.join("No numbers here."))
    }
}
