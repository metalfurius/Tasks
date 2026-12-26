package es.codeoverdose.taskify.client

import es.codeoverdose.taskify.demo.TaskInstant
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

const val HISTORY_PAGE_SIZE = 50
const val HISTORY_SEGMENT_MAX = 250

/** One explicit browsing generation of a fixed civil cutoff. Never persisted. */
data class HistoryWindow(val cutoff: TaskInstant, val id: String) { init { require(id.isNotBlank()) } }
/** Opaque to Compose/model; the transport must validate its creator, ticket and window. */
interface HistoryCursor
/** Ordered by the query, not by a local text/ID sort. The lookahead is NEVER displayed. */
data class HistorySegment(val rows: List<HistoryRecord>, val hasMore: Boolean, val next: HistoryCursor?)

fun validHistorySegmentLimit(limit: Int): Boolean = limit in HISTORY_PAGE_SIZE..HISTORY_SEGMENT_MAX && limit % HISTORY_PAGE_SIZE == 0

/** Preserve the accepted browsing zone for both cutoff and entries, not a later device zone. */
fun historyLocalLabel(value: TaskInstant, zone: ZoneId): String =
    Instant.ofEpochSecond(value.seconds, value.nanoseconds.toLong()).atZone(zone)
        .format(DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm"))
