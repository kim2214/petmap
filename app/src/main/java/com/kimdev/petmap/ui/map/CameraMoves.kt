package com.kimdev.petmap.ui.map

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * 카메라 이동([move])이 끝난 뒤 [after] 를 실행한다 — 사용자가 지도를 건드려 이동이 끊겼을 때도.
 *
 * naver-map-compose 의 `CameraPositionState.animate` 는 애니메이션이 끊기면 CancellationException 을 던진다
 * (다른 animate·터치가 가로챈 경우). 그대로 두면 뒤에 이어 둔 도착지 조회가 조용히 사라져, 지역을 고른 뒤
 * 날아가는 지도를 손으로 잡으면 옛 마커(또는 로딩 표시)가 그대로 남았다. 끊긴 자리에서도 조회는 해야 한다.
 *
 * 호출한 코루틴 자체가 취소된 경우(화면 이탈)는 [after] 를 실행하지 않고 취소를 그대로 전파한다.
 */
internal suspend fun moveCameraThen(move: suspend () -> Unit, after: () -> Unit) {
    try {
        move()
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive() // 우리 쪽이 취소된 것이면 여기서 다시 던진다
    }
    after()
}
