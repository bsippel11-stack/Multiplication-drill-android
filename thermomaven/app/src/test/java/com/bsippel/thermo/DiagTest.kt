package com.bsippel.thermo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DiagTest {
    @Test fun masksEmailsTokensAndCodes() {
        val out = Diag.redact(
            "user bob.smith@example.com token bcd4596f1bb8419a92669c8017bf25e8 " +
                "brillion.x://oauth/redirect?code=SECRET123&state=1",
        )
        assertFalse(out.contains("bob.smith"))
        assertFalse(out.contains("bcd4596f1bb8419a92669c8017bf25e8"))
        assertFalse(out.contains("SECRET123"))
        assertEquals("b***@example.com", Diag.redact("bob.smith@example.com"))
    }
}
