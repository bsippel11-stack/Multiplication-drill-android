package com.bsippel.audiobooks

import org.junit.Assert.assertFalse
import org.junit.Test

/** Out-of-credit (and other transient) lookup failures must not latch a book as looked-up. */
class LatchTest {
    @Test fun outOfCreditAndTransientErrorsRetry() {
        // The real message Anthropic returns when the account has no credit.
        assertFalse(Sync.latchAfter(RuntimeException(
            "400 Your credit balance is too low to access the Anthropic API. Please go to Plans & Billing")))
        // Transient network trouble.
        assertFalse(Sync.latchAfter(java.net.SocketTimeoutException("timeout")))
        assertFalse(Sync.latchAfter(java.net.UnknownHostException("api.anthropic.com")))
        // A credit error wrapped as the cause is still found.
        assertFalse(Sync.latchAfter(RuntimeException("wrapper", IllegalStateException("credit balance too low"))))
        // A plain non-credit error that isn't a BadRequest is also retried.
        assertFalse(Sync.latchAfter(java.io.IOException("stream closed")))
    }
}
