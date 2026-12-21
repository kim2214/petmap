package com.kimdev.petmap.core.ads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 광고 동의 수집 문: 한 번에 하나만, 광고를 요청할 수 있는 결과가 나올 때까지만 다시 시도한다. */
class ConsentGatherGateTest {

    private val gate = ConsentGatherGate()

    @Test
    fun `진행 중에는 다시 시작하지 않는다`() {
        assertTrue(gate.tryStart())
        assertFalse(gate.tryStart()) // 회전·복귀로 또 불려도 요청이 겹치지 않는다
    }

    @Test
    fun `쓸 수 있는 결과로 끝나면 그 프로세스에서는 다시 수집하지 않는다`() {
        gate.tryStart()
        gate.finished(usable = true)

        assertFalse(gate.tryStart())
    }

    @Test
    fun `광고를 요청할 수 없는 채로 끝나면 다음 호출이 다시 시도한다`() {
        // 첫 실행이 오프라인: 동의 정보 갱신 실패 + 저장된 동의 없음
        gate.tryStart()
        gate.finished(usable = false)

        assertTrue(gate.tryStart()) // 화면에 돌아왔을 때
        assertFalse(gate.tryStart())
        gate.finished(usable = true) // 이번엔 성공

        assertFalse(gate.tryStart())
    }
}
