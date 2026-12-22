package com.kimdev.petmap.core.location

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreshFixTest {

    private val now = 10_000_000_000_000L // 부팅 뒤 경과 시간(ns)
    private fun msAgo(ms: Long) = now - ms * 1_000_000L

    @Test
    fun `방금 잡은 위치는 쓴다`() {
        assertTrue(isFreshFix(msAgo(0), now))
        assertTrue(isFreshFix(msAgo(60_000), now))
        assertTrue(isFreshFix(msAgo(LAST_LOCATION_MAX_AGE_MS), now))
    }

    @Test
    fun `몇 시간 전 위치는 쓰지 않는다`() {
        assertFalse(isFreshFix(msAgo(LAST_LOCATION_MAX_AGE_MS + 1), now))
        assertFalse(isFreshFix(msAgo(3 * 60 * 60_000L), now))
    }

    @Test
    fun `시각이 앞선 위치는 방금 잡은 것으로 본다`() {
        assertTrue(isFreshFix(now + 5_000_000L, now))
    }
}
