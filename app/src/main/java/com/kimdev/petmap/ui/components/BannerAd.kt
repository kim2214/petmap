package com.kimdev.petmap.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.LoadAdError
import com.kimdev.petmap.BuildConfig
import com.kimdev.petmap.core.ads.AdsConsent
import kotlinx.coroutines.delay

/** 로드 실패 재시도 상한과 기본 지연(선형 백오프: 지연 × 시도 횟수) */
private const val MAX_RETRY = 3
private const val RETRY_DELAY_MS = 5_000L

/**
 * 화면 하단 적응형 배너 광고. 광고 단위 ID 는 BuildConfig(ADMOB_BANNER_UNIT_ID)에서 주입.
 * 기본값은 Google 공식 테스트 ID 라 개발 중엔 항상 테스트 광고가 표시된다.
 *
 * 하단탭 Scaffold 에 한 번만 배치해 탭을 옮겨도 AdView 가 유지된다
 * (화면마다 두면 탭 전환마다 파괴·재요청되어 노출/요청 비율이 나빠진다).
 */
/**
 * @param visible false 면 높이 0 으로 접고 자동 갱신을 멈춘다(pause). 컴포지션에서 빼지 않아
 *   AdView 와 로드된 광고가 유지되고, 다시 보일 때 재요청 없이 그대로 노출된다.
 */
@Composable
fun BannerAd(modifier: Modifier = Modifier, visible: Boolean = true) {
    // UMP 동의 후 MobileAds 초기화가 끝나야 로드가 성공한다. 초기화 전에 요청하면 실패하고
    // 재시도가 없으면 첫 세션 내내 빈 배너가 된다.
    val adsReady by AdsConsent.adsReady.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // 화면 전체 폭이 아니라 실제 윈도우 폭(멀티윈도우·폴더블 대응). Configuration.screenWidthDp 는
    // 이런 환경에서 부정확할 수 있어 containerSize(px) → dp 변환을 쓴다.
    val density = LocalDensity.current
    val windowWidthDp = with(density) { LocalWindowInfo.current.containerSize.width.toDp() }.value.toInt()
    // 25.x 에서 getCurrentOrientation... 은 deprecated 지만, 대체인 getLarge*(더 큰 배너)는
    // 화면 점유가 달라지는 별개 상품이라 의도적으로 유지한다. 전환은 수익/UX 검토 후 결정할 것.
    @Suppress("DEPRECATION")
    val adSize = remember(windowWidthDp) {
        AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(context, windowWidthDp)
    }
    val adView = remember(adSize) {
        AdView(context).apply {
            setAdSize(adSize)
            adUnitId = BuildConfig.ADMOB_BANNER_UNIT_ID
        }
    }
    var attempt by remember(adView) { mutableIntStateOf(0) }

    DisposableEffect(adView) {
        adView.adListener = object : AdListener() {
            override fun onAdFailedToLoad(error: LoadAdError) {
                if (attempt < MAX_RETRY) attempt++
            }
        }
        onDispose { adView.destroy() }
    }

    // 앱이 백그라운드이거나 배너가 접혀 있을 때 자동 갱신을 멈춘다(노출되지 않는 광고 요청 방지).
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumed by remember { mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> resumed = false
                Lifecycle.Event.ON_RESUME -> resumed = true
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val active = resumed && visible
    LaunchedEffect(adView, active) {
        if (active) adView.resume() else adView.pause()
        // 재시도를 다 쓴 채 멈춰 있었다면(오프라인으로 시작 등) 다시 보일 때 처음부터 시도한다.
        // 자동 갱신은 한 번이라도 로드에 성공해야 돌기 때문에, 이게 없으면 세션 내내 빈 배너로 남는다.
        if (active && attempt >= MAX_RETRY) attempt = 0
    }

    LaunchedEffect(adsReady, attempt, adView) {
        if (!adsReady) return@LaunchedEffect
        if (attempt > 0) delay(RETRY_DELAY_MS * attempt)
        adView.loadAd(AdRequest.Builder().build())
    }

    // 로드 성공 여부와 무관하게 높이를 예약 → 광고가 늦게 채워질 때 목록이 밀리는 점프 방지.
    // 숨김 상태에서는 자식을 정상 크기로 측정만 하고 배치하지 않는다(높이 0, 그리기·시맨틱 제외) —
    // AdView 를 0 높이로 측정하면 SDK 가 크기를 잃는다.
    Box(
        modifier = modifier
            .fillMaxWidth()
            // layout 이 height 보다 앞(바깥)이어야 한다. 뒤에 두면 height 가 건 고정 제약이 0 을 다시 광고 높이로
            // 끌어올려, 하단탭이 없는 화면(상세·포커스 지도·라이선스) 바닥에 광고 높이만큼 빈 띠가 남는다.
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                layout(placeable.width, if (visible) placeable.height else 0) {
                    if (visible) placeable.placeRelative(0, 0)
                }
            }
            .height(adSize.height.dp),
    ) {
        if (adsReady) {
            // factory 는 한 번만 실행된다 → 크기가 바뀌어 AdView 를 새로 만들면 key 로 뷰도 교체해야 한다.
            // 아니면 화면엔 destroy 된 옛 AdView 가 남고 새 AdView 는 붙지 않은 채 광고만 요청한다.
            key(adView) {
                AndroidView(modifier = Modifier.fillMaxWidth(), factory = { adView })
            }
        }
    }
}
