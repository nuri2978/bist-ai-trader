package com.bistaitrader.core.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.min

/**
 * Politeness rules for public sites:
 *  - at most one request per symbol per [perSymbolMs] (default 1 minute) — a cached answer
 *    must be used inside that window;
 *  - at least [globalGapMs] between any two requests to the same source;
 *  - after HTTP 429/403 the source backs off exponentially (1, 2, 4 … min, capped at
 *    [maxBackoffMs]); a later success resets the back-off.
 */
class RateLimiter(
    private val clock: () -> Long = System::currentTimeMillis,
    private val perSymbolMs: Long = 60_000L,
    private val globalGapMs: Long = 1_500L,
    private val baseBackoffMs: Long = 60_000L,
    private val maxBackoffMs: Long = 30 * 60_000L,
) {
    private val mutex = Mutex()
    private val lastPerKey = HashMap<String, Long>()
    private val lastPerSource = HashMap<String, Long>()
    private val failures = HashMap<String, Int>()
    private val blockedUntil = HashMap<String, Long>()

    /** Milliseconds until [source] may be called for [symbol]; 0 = now. */
    suspend fun waitMs(source: String, symbol: String): Long = mutex.withLock {
        val now = clock()
        val a = (lastPerKey["$source|$symbol"] ?: Long.MIN_VALUE / 2) + perSymbolMs - now
        val b = (lastPerSource[source] ?: Long.MIN_VALUE / 2) + globalGapMs - now
        maxOf(0L, a, b)
    }

    suspend fun isBackingOff(source: String): Boolean = mutex.withLock { (blockedUntil[source] ?: 0L) > clock() }

    suspend fun backoffUntil(source: String): Long? = mutex.withLock { blockedUntil[source]?.takeIf { it > clock() } }

    suspend fun recordRequest(source: String, symbol: String) = mutex.withLock {
        val now = clock()
        lastPerKey["$source|$symbol"] = now
        lastPerSource[source] = now
    }

    suspend fun recordSuccess(source: String) = mutex.withLock {
        failures.remove(source); blockedUntil.remove(source)
    }

    /** Registers a 429/403; returns the back-off duration applied. */
    suspend fun recordRateLimited(source: String, retryAfterSec: Long?): Long = mutex.withLock {
        val n = (failures[source] ?: 0) + 1
        failures[source] = n
        val exp = min(maxBackoffMs, baseBackoffMs shl min(n - 1, 10))
        val d = maxOf(exp, (retryAfterSec ?: 0L) * 1000)
        blockedUntil[source] = clock() + d
        d
    }
}
