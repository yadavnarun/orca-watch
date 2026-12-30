package dev.orcawatch

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class SnoozeTimesTest {
    private val zone = ZoneId.of("Asia/Kolkata")

    private fun names(day: Int, hour: Int) =
        snoozeTimes(ZonedDateTime.of(2026, 12, day, hour, 30, 0, 0, zone).toInstant().toEpochMilli(), zone)

    @Test
    fun offersOnlyTimesStillAhead() {
        val wednesday = names(30, 10)
        assertEquals(listOf("In an hour", "This evening", "Tomorrow morning", "Monday morning"), wednesday.map { it.first })
        assertEquals(wednesday.sortedBy { it.second }, wednesday)
        assertEquals("no evening left at half past five", listOf("In an hour", "Tomorrow morning", "Monday morning"), names(30, 17).map { it.first })
        assertEquals("on Sunday, tomorrow is Monday", listOf("In an hour", "This evening", "Tomorrow morning"), names(27, 10).map { it.first })
    }
}
