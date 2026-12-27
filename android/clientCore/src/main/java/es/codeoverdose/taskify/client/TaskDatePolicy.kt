package es.codeoverdose.taskify.client

import es.codeoverdose.taskify.demo.TaskInstant
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

internal enum class RelativeDueDay { TODAY, TOMORROW, OTHER }

enum class DueDateProblem { MALFORMED, OUT_OF_RANGE, NONEXISTENT, AMBIGUOUS }
class DueDateException(val problem: DueDateProblem) : IllegalArgumentException(problem.name)

/** Civil dates are selected in UTC calendar-day coordinates, then combined with local wall time. */
object TaskDatePolicy {
    private val canonical = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)

    fun civil(input: String): LocalDateTime = try {
        LocalDateTime.parse(input.trim(), canonical)
    } catch (_: DateTimeException) { throw DueDateException(DueDateProblem.MALFORMED) }

    fun summarize(input: String, locale: Locale = SPANISH_LOCALE): String =
        civil(input).format(DateTimeFormatter.ofPattern("d MMM uuuu · HH:mm", locale))

    internal fun clockLabel(input: String): String =
        civil(input).format(DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT))

    internal fun relativeDay(input: String, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): RelativeDueDay {
        val today = now.atZone(zone).toLocalDate()
        return when (civil(input).toLocalDate()) {
            today -> RelativeDueDay.TODAY
            today.plusDays(1) -> RelativeDueDay.TOMORROW
            else -> RelativeDueDay.OTHER
        }
    }
    fun format(value: TaskInstant, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochSecond(value.seconds, value.nanoseconds.toLong()).atZone(zone).format(canonical)

    /** Material date picker millis encode midnight UTC, NOT an instant at the user's midnight. */
    fun pickerDayMillis(day: LocalDate): Long = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    fun pickerDay(millis: Long): LocalDate {
        return try {
            val day = Instant.ofEpochMilli(millis).atOffset(ZoneOffset.UTC).toLocalDate()
            if (pickerDayMillis(day) != millis) throw DueDateException(DueDateProblem.MALFORMED)
            day
        } catch (_: DateTimeException) { throw DueDateException(DueDateProblem.MALFORMED) }
        catch (_: ArithmeticException) { throw DueDateException(DueDateProblem.MALFORMED) }
    }
    fun pickerCivil(dayMillis: Long, hour: Int, minute: Int): String {
        val day = pickerDay(dayMillis)
        val time = try { LocalTime.of(hour, minute) } catch (_: DateTimeException) {
            throw DueDateException(DueDateProblem.MALFORMED)
        }
        return day.atTime(time).format(canonical)
    }

    fun isSelectableDay(day: LocalDate, now: LocalDateTime): Boolean =
        !day.isBefore(now.toLocalDate()) && !day.isAfter(now.plusYears(1).toLocalDate())

    fun parseDue(input: String, zone: ZoneId = ZoneId.systemDefault(), now: LocalDateTime = LocalDateTime.now(zone)): TaskInstant? {
        if (input.isBlank()) return null
        val date = civil(input)
        if (!isSelectableDay(date.toLocalDate(), now) || date.isAfter(now.plusYears(1))) {
            throw DueDateException(DueDateProblem.OUT_OF_RANGE)
        }
        val offsets = zone.rules.getValidOffsets(date)
        if (offsets.isEmpty()) throw DueDateException(DueDateProblem.NONEXISTENT)
        if (offsets.size != 1) throw DueDateException(DueDateProblem.AMBIGUOUS)
        val instant = date.toInstant(offsets.single())
        return TaskInstant(instant.epochSecond, instant.nano)
    }
}
