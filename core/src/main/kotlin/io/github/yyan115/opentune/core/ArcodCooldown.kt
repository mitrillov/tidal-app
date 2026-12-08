package io.github.yyan115.opentune.core

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

object ArcodCooldown {
    fun retryAt(retryAfter: String?, now: Long, attempt: Int): Long {
        val header = retryAfter?.trim().orEmpty()
        val seconds = header.toLongOrNull()?.takeIf { it >= 0 && it <= (Long.MAX_VALUE - now) / 1000 }
        val serverTime = if (seconds != null) now + seconds * 1000 else runCatching {
            ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        }.getOrNull()
        val backoff = (60_000L shl attempt.coerceIn(0, 4)).coerceAtMost(900_000L)
        return serverTime?.takeIf { it > now } ?: (now + backoff)
    }
}
