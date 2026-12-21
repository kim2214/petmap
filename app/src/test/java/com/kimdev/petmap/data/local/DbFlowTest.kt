package com.kimdev.petmap.data.local

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class DbFlowTest {

    /** 처음 [failures] 번의 구독은 DB 열기 실패처럼 던지고, 그 뒤로는 값을 낸다 */
    private class FlakyDb(private val failures: Int) {
        var subscriptions = 0
        val favorites = flow {
            if (++subscriptions <= failures) throw IOException("database or disk is full")
            emit(listOf("a", "b"))
        }
    }

    @Test
    fun `DB 가 열리면 값을 그대로 낸다`() = runTest {
        val db = FlakyDb(failures = 0)
        assertEquals(listOf(listOf("a", "b")), db.favorites.emptyWhileDbUnavailable(emptyList()).toList())
        assertEquals(1, db.subscriptions)
    }

    @Test
    fun `열기 실패는 던지지 않고 빈 값을 낸 뒤, 다시 구독해 열리면 실제 값을 낸다`() = runTest {
        val db = FlakyDb(failures = 2)
        val failures = mutableListOf<Throwable>()
        val seen = db.favorites
            .emptyWhileDbUnavailable(emptyList(), onFailure = { failures += it })
            .take(3)
            .toList()
        assertEquals(listOf(emptyList(), emptyList(), listOf("a", "b")), seen)
        assertEquals(2, failures.size)
        assertTrue(failures.all { it is IOException })
    }

    @Test
    fun `재시도 간격은 두 배씩 늘고 상한에서 멈춘다`() = runTest {
        val db = FlakyDb(failures = Int.MAX_VALUE)
        val job = launch {
            db.favorites.emptyWhileDbUnavailable(emptyList(), firstDelayMs = 1_000, maxDelayMs = 4_000).collect {}
        }
        runCurrent()
        assertEquals(1, db.subscriptions)
        advanceTimeBy(999); runCurrent()
        assertEquals(1, db.subscriptions)
        advanceTimeBy(1); runCurrent()          // 1초 뒤 두 번째
        assertEquals(2, db.subscriptions)
        advanceTimeBy(2_000); runCurrent()      // 2초 뒤 세 번째
        assertEquals(3, db.subscriptions)
        advanceTimeBy(4_000); runCurrent()      // 4초 뒤 네 번째
        assertEquals(4, db.subscriptions)
        advanceTimeBy(4_000); runCurrent()      // 상한 4초 유지
        assertEquals(5, db.subscriptions)
        job.cancel()
    }

    @Test
    fun `Error 는 삼키지 않는다`() = runTest {
        val broken = flow<List<String>> { throw OutOfMemoryError("boom") }
        val thrown = runCatching { broken.emptyWhileDbUnavailable(emptyList()).toList() }.exceptionOrNull()
        assertTrue(thrown is OutOfMemoryError)
    }
}
