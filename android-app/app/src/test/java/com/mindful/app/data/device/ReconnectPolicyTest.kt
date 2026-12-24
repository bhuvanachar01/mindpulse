package com.mindful.app.data.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReconnectPolicyTest {

    @Test
    fun `default policy backs off exponentially, caps, and gives up after six attempts`() {
        val p = ReconnectPolicy()
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 16_000L), (1..6).map { p.delayBefore(it) })
        assertNull(p.delayBefore(7))
        assertNull(p.delayBefore(0))
    }

    @Test
    fun `custom policy respects its own limits`() {
        val p = ReconnectPolicy(maxAttempts = 3, initialDelayMillis = 500, maxDelayMillis = 800)
        assertEquals(listOf(500L, 800L, 800L), (1..3).map { p.delayBefore(it) })
        assertNull(p.delayBefore(4))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `zero attempts is rejected`() {
        ReconnectPolicy(maxAttempts = 0, initialDelayMillis = 1, maxDelayMillis = 1)
    }
}
