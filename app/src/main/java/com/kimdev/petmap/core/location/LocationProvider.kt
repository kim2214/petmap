package com.kimdev.petmap.core.location

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

data class UserLocation(val lat: Double, val lng: Double)

/**
 * 화면이 다시 보일 때 거리 기준 위치를 바꿀 최소 이동 거리. 이보다 적게 움직였으면 그대로 둔다 —
 * 위치 오차만으로 목록을 다시 조회하거나 순서가 흔들리지 않게 한다.
 */
const val LOCATION_REFRESH_METERS = 200.0

/**
 * 기기에 남아 있는 "마지막 위치"를 믿는 최대 나이. 이보다 오래됐으면 새로 잡는다 — 다른 앱이 몇 시간 전
 * 다른 도시에서 남긴 위치로 "내 주변"·거리순을 계산하지 않게 한다.
 */
const val LAST_LOCATION_MAX_AGE_MS = 5 * 60_000L

/** 위치를 잡은 시각([fixElapsedNanos], 부팅 뒤 경과 시간)이 [nowElapsedNanos] 기준으로 아직 쓸 만한가. */
internal fun isFreshFix(fixElapsedNanos: Long, nowElapsedNanos: Long): Boolean {
    val ageMs = (nowElapsedNanos - fixElapsedNanos) / 1_000_000L
    // 음수(시계 이상)는 방금 잡은 것으로 본다
    return ageMs <= LAST_LOCATION_MAX_AGE_MS
}

/** 마지막 위치 조회 추상화. 권한 확인은 호출 측(UI)에서 처리한다. */
interface LocationProvider {
    /** 마지막으로 알려진 위치. 권한 미허용·위치 없음·너무 오래됨([LAST_LOCATION_MAX_AGE_MS])·실패 시 null. */
    suspend fun lastLocation(): UserLocation?

    /**
     * 단발성 현재 위치 요청. 콜드스타트 직후처럼 [lastLocation] 이 null 일 때 보완용.
     * 새로 못 잡으면(실내 등) 오래된 마지막 위치라도 돌려준다 — 없는 것보다 낫다.
     * 권한 미허용·위치 없음·실패 시 null.
     */
    suspend fun currentLocation(): UserLocation?
}

/** FusedLocationProvider 래퍼. */
@Singleton
class LocationProviderImpl @Inject constructor(
    @ApplicationContext private val context: Context,
) : LocationProvider {
    private val client = LocationServices.getFusedLocationProviderClient(context)

    @SuppressLint("MissingPermission")
    override suspend fun lastLocation(): UserLocation? = cached(freshOnly = true)

    @SuppressLint("MissingPermission")
    private suspend fun cached(freshOnly: Boolean): UserLocation? =
        try {
            client.lastLocation.await()
                ?.takeIf { !freshOnly || isFreshFix(it.elapsedRealtimeNanos, SystemClock.elapsedRealtimeNanos()) }
                ?.let { UserLocation(it.latitude, it.longitude) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "lastLocation failed: ${e.message}")
            null
        }

    @SuppressLint("MissingPermission")
    override suspend fun currentLocation(): UserLocation? {
        // 실내·기내 모드 등 fix 를 못 잡는 상황에서 무기한 대기하지 않도록 타임아웃을 둔다.
        val cts = CancellationTokenSource()
        val fresh = try {
            withTimeoutOrNull(CURRENT_LOCATION_TIMEOUT_MS) {
                client.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, cts.token)
                    .await()?.let { UserLocation(it.latitude, it.longitude) }
            }
        } catch (e: CancellationException) {
            // 호출 코루틴 취소(화면 이탈 등)는 삼키지 않고 전파한다
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "currentLocation failed: ${e.message}")
            null
        } finally {
            // 타임아웃·외부 취소·실패 어느 경로든 GPS 요청을 정리한다(완료 후 cancel 은 no-op)
            cts.cancel()
        }
        return fresh ?: cached(freshOnly = false)
    }

    companion object {
        private const val TAG = "LocationProvider"
        private const val CURRENT_LOCATION_TIMEOUT_MS = 8_000L
    }
}
