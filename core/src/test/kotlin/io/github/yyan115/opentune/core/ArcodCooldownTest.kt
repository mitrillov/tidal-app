package io.github.yyan115.opentune.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class ArcodCooldownTest {
    private val now = Instant.parse("2026-12-08T11:00:00Z").toEpochMilli()

    @Test fun followsRetryAfterSecondsOrDate() {
        assertEquals(now + 90_000, ArcodCooldown.retryAt("90", now, 0))
        assertEquals(now + 120_000, ArcodCooldown.retryAt("Tue, 8 Dec 2026 11:02:00 GMT", now, 0))
    }

    @Test fun missingOrExpiredRetryAfterUsesBoundedBackoff() {
        assertEquals(now + 60_000, ArcodCooldown.retryAt(null, now, 0))
        assertEquals(now + 120_000, ArcodCooldown.retryAt("bad header", now, 1))
        assertEquals(now + 900_000, ArcodCooldown.retryAt("Tue, 8 Dec 2026 10:59:00 GMT", now, 15))
    }
}
