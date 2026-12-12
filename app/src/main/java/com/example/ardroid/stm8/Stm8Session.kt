package com.example.ardroid.stm8

import com.example.ardroid.usb.StLinkConnection
import java.io.IOException

/** Result of [Stm8Session.run]: either a value or a final error message. */
class SessionOutcome<T>(val value: T?, val error: String?) {
    val ok: Boolean get() = error == null
}

/**
 * Runs SWIM work with automatic reconnects. On ST-Link V2 clones the first connection after plugging in (or after a
 * failed run) often fails and pressing the button again works. So a failed attempt is retried with a complete
 * reconnect (leave SWIM, re-enter, fresh USB handle), up to [ATTEMPTS] times; the last attempt uses SWIM low speed.
 * Every attempt releases the chip afterwards, successful or not.
 */
object Stm8Session {
    const val ATTEMPTS = 3

    fun <T> run(
        openUsb: () -> Result<StLinkConnection>,
        say: (String) -> Unit,
        pauseBetweenAttemptsMs: Long = 500,
        work: (StLinkSwim) -> T,
    ): SessionOutcome<T> {
        var lastError = "STM8 operation failed"
        for (attempt in 1..ATTEMPTS) {
            if (attempt > 1) {
                say("Attempt $attempt of $ATTEMPTS: reconnecting from scratch")
                if (pauseBetweenAttemptsMs > 0) Thread.sleep(pauseBetweenAttemptsMs)
            }
            val fast = attempt < ATTEMPTS
            val usb = openUsb().getOrElse { return SessionOutcome(null, it.message ?: "Cannot open the ST-Link") }
            val swim = StLinkSwim(usb, say)
            var ok = false
            try {
                say("Connecting to ST-Link..." + if (fast) "" else " (SWIM low speed)")
                swim.open(fast)
                val v = work(swim)
                ok = true
                return SessionOutcome(v, null)
            } catch (e: FlashException) {
                lastError = e.message ?: lastError
                say("Attempt $attempt failed: $lastError")
                if (!e.retryable) return SessionOutcome(null, lastError)
            } catch (e: IOException) {
                lastError = e.message ?: lastError
                say("Attempt $attempt failed: $lastError")
            } catch (t: Throwable) {
                say("STM8 error: ${t.message}")
                return SessionOutcome(null, t.message ?: lastError)
            } finally {
                if (ok) swim.close() else swim.release()
                usb.close()
            }
        }
        return SessionOutcome(null, "$lastError (gave up after $ATTEMPTS attempts)")
    }
}
