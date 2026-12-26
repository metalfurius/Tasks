package es.codeoverdose.taskify.client

import es.codeoverdose.taskify.demo.TaskInstant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

object TaskDatePolicy {
    fun parseDue(input: String, zone: ZoneId = ZoneId.systemDefault(), now: LocalDateTime = LocalDateTime.now(zone)): TaskInstant? {
        if (input.isBlank()) return null
        val date = LocalDateTime.parse(input.trim(), DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm").withResolverStyle(ResolverStyle.STRICT))
        require(!date.toLocalDate().isBefore(now.toLocalDate()) && !date.isAfter(now.plusYears(1)))
        // Do not silently reinterpret a nonexistent/ambiguous wall-clock time.
        val offsets = zone.rules.getValidOffsets(date)
        require(offsets.size == 1)
        val instant = date.toInstant(offsets.single())
        return TaskInstant(instant.epochSecond, instant.nano)
    }
}
