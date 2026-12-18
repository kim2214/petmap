package com.kimdev.petmap.fake

import com.kimdev.petmap.core.location.LocationProvider
import com.kimdev.petmap.core.location.UserLocation

/** 고정 위치를 반환하는 LocationProvider 페이크. null 이면 위치 미허용 상황. */
class FakeLocationProvider(var location: UserLocation? = null) : LocationProvider {
    /** 0 보다 크면 위치를 그만큼 늦게 돌려준다(첫 조회가 위치보다 먼저 끝나는 상황 재현) */
    var delayMs: Long = 0

    override suspend fun lastLocation(): UserLocation? {
        if (delayMs > 0) kotlinx.coroutines.delay(delayMs)
        return location
    }
    override suspend fun currentLocation(): UserLocation? = location
}
