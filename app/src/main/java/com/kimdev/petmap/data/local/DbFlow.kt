package com.kimdev.petmap.data.local

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.retryWhen

/**
 * DB 를 열 수 없는 동안(저장 공간 부족으로 에셋 복사 실패·파일 손상) Room 의 Flow 는 수집하는 쪽으로 예외를 던진다.
 * ViewModel 이 그대로 collect 하면 "준비 실패" 안내를 띄우기도 전에 앱이 죽는다.
 * → 실패하면 [empty] 를 내고 잠시 뒤 다시 구독한다. 공간을 비우고 "다시 시도"로 DB 가 열리면 다음 구독부터 실제 값이 나온다.
 *
 * 재시도 간격은 [firstDelayMs] 에서 두 배씩 늘어 [maxDelayMs] 까지 — 열 때마다 에셋 복사를 다시 시도하므로 촘촘히 돌리지 않는다.
 */
internal fun <T> Flow<T>.emptyWhileDbUnavailable(
    empty: T,
    firstDelayMs: Long = 2_000,
    maxDelayMs: Long = 30_000,
    onFailure: (Throwable) -> Unit = {},
): Flow<T> = retryWhen { cause, attempt ->
    if (cause !is Exception) return@retryWhen false // OOM 같은 Error 는 삼키지 않는다
    onFailure(cause)
    emit(empty)
    delay((firstDelayMs shl attempt.coerceAtMost(10).toInt()).coerceAtMost(maxDelayMs))
    true
}
