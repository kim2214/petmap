package com.kimdev.petmap.ui.map

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CameraMovesTest {

    @Test
    fun `이동이 끝나면 뒤 작업을 실행한다`() = runTest {
        val order = mutableListOf<String>()
        moveCameraThen(move = { order += "move" }) { order += "after" }
        assertEquals(listOf("move", "after"), order)
    }

    @Test
    fun `사용자가 지도를 건드려 이동이 끊겨도 뒤 작업을 실행한다`() = runTest {
        var ran = false
        // naver-map-compose 의 animate 가 끊겼을 때 던지는 것과 같은 예외
        moveCameraThen(move = { throw CancellationException("Animation cancelled") }) { ran = true }
        assertTrue(ran)
    }

    @Test
    fun `화면을 떠나 코루틴이 취소되면 뒤 작업을 실행하지 않는다`() = runTest {
        var ran = false
        val job = launch { moveCameraThen(move = { awaitCancellation() }) { ran = true } }
        runCurrent()
        job.cancel()
        runCurrent()
        assertEquals(false, ran)
        assertTrue(job.isCancelled)
    }

    @Test
    fun `이동 중 다른 오류는 삼키지 않는다`() = runTest {
        var ran = false
        val thrown = runCatching {
            moveCameraThen(move = { throw IllegalStateException("boom") }) { ran = true }
        }.exceptionOrNull()
        assertTrue(thrown is IllegalStateException)
        assertEquals(false, ran)
    }

    @Test
    fun `내 위치 버튼이 띄운 권한 요청이 허용으로 끝났을 때만 따라가기를 켠다`() {
        assertTrue(followAfterPermissionResult(pendingFollow = true, granted = true))
        assertFalse(followAfterPermissionResult(pendingFollow = true, granted = false)) // 거부
        assertFalse(followAfterPermissionResult(pendingFollow = false, granted = true)) // 첫 진입 자동 요청의 결과
        assertFalse(followAfterPermissionResult(pendingFollow = false, granted = false))
    }
}
