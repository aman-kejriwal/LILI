package com.example.skydive.data

import org.junit.Assert.*
import org.junit.Test

class ServiceErrorTest {
    @Test fun specificCodeWinsOverGeneralType() {
        val code = serviceCode("client_upgrade_required", "invalid_request_error")
        assertEquals("client_upgrade_required", code)
        assertTrue(serviceMessage(code, false).contains("newer version"))
    }

    @Test fun unknownTextIsNeverDisplayed() {
        assertEquals("server_error", serviceCode(null, "private text", "server_error"))
        assertEquals("unclassified", serviceCode("private text"))
        assertFalse(serviceMessage("private text", false).contains("private text"))
    }

    @Test fun warningOnlyAfterCommands() {
        assertFalse(serviceMessage("rate_limit_error", false).contains("last action"))
        assertTrue(serviceMessage("rate_limit_error", true).contains("last action"))
    }

    @Test fun rateLimitsUseOnlyPositiveServerDelays() {
        assertTrue(serviceMessage("rate_limit_exceeded", false, 45).contains("45 seconds"))
        assertTrue(serviceMessage("rate_limit_error", false, -1).contains("Usage & history"))
        assertFalse(serviceMessage("server_error", false, 45).contains("45 seconds"))
    }
}
