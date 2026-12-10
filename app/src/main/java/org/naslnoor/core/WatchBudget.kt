package org.naslnoor.core

import java.time.ZoneId

object WatchBudget {
    private const val MILLIS_PER_MINUTE = 60_000L

    fun left(minutes: Int, usedMs: Long): Long =
        if (minutes == 0) Long.MAX_VALUE else (minutes * MILLIS_PER_MINUTE - usedMs).coerceAtLeast(0)

    fun day(nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        java.time.Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate().toString()
}
