package es.codeoverdose.taskify.client

import es.codeoverdose.taskify.demo.TaskInstant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class TaskLocaleTest {
    @Test fun firstSupportedPreferenceOrSpanishWithoutGlobalLocaleMutation() {
        val original = Locale.getDefault()
        val es = Locale.forLanguageTag("es-MX")
        val fr = Locale.forLanguageTag("fr-CA")
        val en = Locale.forLanguageTag("en-GB")
        val unsupported = Locale.forLanguageTag("de-DE")
        assertEquals(es, supportedTaskLocale(listOf(es, en)))
        assertEquals(fr, supportedTaskLocale(listOf(unsupported, fr, es)))
        assertEquals(en, supportedTaskLocale(listOf(en, fr)))
        assertEquals(SPANISH_LOCALE, supportedTaskLocale(listOf(unsupported)))
        assertEquals(SPANISH_LOCALE, supportedTaskLocale(emptyList()))
        assertEquals(original, Locale.getDefault())
    }

    @Test fun humanDatesAndCalendarHeadingsUseLocaleWithoutReencodingExactInstant() {
        val due = TaskInstant(1798718400L, 123456789)
        val canonical = TaskDatePolicy.format(due, ZoneId.of("UTC"))
        val date = LocalDate.of(2026, 12, 31)
        val month = YearMonth.of(2026, 12)
        val es = SPANISH_LOCALE
        val en = Locale.forLanguageTag("en-GB")
        val fr = Locale.forLanguageTag("fr-FR")
        assertEquals("diciembre 2026", calendarMonthLabel(month, es))
        assertEquals("December 2026", calendarMonthLabel(month, en))
        assertEquals("décembre 2026", calendarMonthLabel(month, fr))
        assertEquals("jueves 31", calendarDayLabel(date, es))
        assertEquals("Thursday 31", calendarDayLabel(date, en))
        assertEquals("jeudi 31", calendarDayLabel(date, fr))
        assertEquals("2026-12-31 12:00", canonical)
        assertEquals(3, listOf(es, en, fr).map { TaskDatePolicy.summarize(canonical, it) }.toSet().size)
        assertEquals(123456789, due.nanoseconds)
        assertEquals(canonical, TaskDatePolicy.format(due, ZoneId.of("UTC")))
    }
}
