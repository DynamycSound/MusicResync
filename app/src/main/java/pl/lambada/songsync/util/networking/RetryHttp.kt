package pl.lambada.songsync.util.networking

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import pl.lambada.songsync.util.EmptyQueryException
import pl.lambada.songsync.util.NoTrackFoundException
import java.io.IOException
import kotlin.math.min
import kotlin.random.Random

/** The service refuses requests for a while (rate limit), so asking again right away is pointless. */
class ServiceBusyException(service: String) : IOException("$service is busy, pausing")

/** Remembers that a service asked for fewer requests, and holds further ones back for [pauseMs]. */
class RateLimitPause(private val service: String, private val pauseMs: Long = 60_000L) {
    @Volatile
    private var pausedUntil = 0L

    /** Throws while the pause lasts. */
    fun check() {
        if (System.currentTimeMillis() < pausedUntil) throw ServiceBusyException(service)
    }

    /** Starts the pause. */
    fun begin(): Nothing {
        pausedUntil = System.currentTimeMillis() + pauseMs
        throw ServiceBusyException(service)
    }
}

/**
 * Runs [block] with exponential backoff + jitter, retrying transient failures (timeouts, dropped connections,
 * provider hiccups). Never retries a [CancellationException]. After [maxAttempts] it rethrows the last error so
 * the caller can mark the song failed and move on — the batch must never crash on one bad request.
 *
 * Backoff: base * 2^(n-1) plus up to `base` of jitter, capped at [maxDelayMs] (1s -> 2s -> 4s -> ... -> 30s).
 */
suspend fun <T> withRetry(
    maxAttempts: Int = 3,
    baseDelayMs: Long = 1000,
    maxDelayMs: Long = 30_000,
    onRetry: (attempt: Int, delayMs: Long, cause: Throwable) -> Unit = { _, _, _ -> },
    block: suspend () -> T
): T {
    var attempt = 0
    while (true) {
        try {
            return block()
        } catch (c: CancellationException) {
            throw c
        } catch (e: Throwable) {
            attempt++
            // "No track found" / "empty query" are definitive answers, not transient failures -- retrying
            // them just wastes seconds per provider and makes the search feel like it hangs.
            val nonRetryable = e is NoTrackFoundException || e is EmptyQueryException || e is ServiceBusyException
            if (nonRetryable || attempt >= maxAttempts) throw e
            val exp = baseDelayMs shl (attempt - 1)            // base * 2^(attempt-1)
            val delayMs = min(exp + Random.nextLong(0, baseDelayMs.coerceAtLeast(1)), maxDelayMs)
            onRetry(attempt, delayMs, e)
            delay(delayMs)
        }
    }
}

/**
 * [runCatching] for suspending work: failures come back as a [Result], but a cancelled coroutine stays cancelled
 * instead of being mistaken for a failed request.
 */
suspend fun <T> runSuspendCatching(block: suspend () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (c: CancellationException) {
        throw c
    } catch (e: Throwable) {
        Result.failure(e)
    }
