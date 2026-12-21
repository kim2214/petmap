package com.kimdev.petmap

import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kimdev.petmap.core.ads.AdsConsent
import com.kimdev.petmap.core.common.TabReselectBus
import com.kimdev.petmap.core.review.InAppReview
import com.kimdev.petmap.core.update.InAppUpdate
import com.kimdev.petmap.data.local.FontScale
import com.kimdev.petmap.data.local.FontScaleStore
import com.kimdev.petmap.data.local.ThemeMode
import com.kimdev.petmap.data.local.ThemeStore
import com.kimdev.petmap.domain.repository.PlaceRepository
import com.kimdev.petmap.domain.repository.currentPlaceId
import com.kimdev.petmap.ui.components.BannerAd
import com.kimdev.petmap.ui.onboarding.OnboardingPrefs
import com.kimdev.petmap.ui.onboarding.OnboardingScreen
import javax.inject.Inject
import com.kimdev.petmap.ui.navigation.PetMapNavHost
import com.kimdev.petmap.ui.navigation.Routes
import com.kimdev.petmap.ui.navigation.TopLevelDestination
import com.kimdev.petmap.ui.theme.PetMapTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var themeStore: ThemeStore
    @Inject lateinit var fontScaleStore: FontScaleStore
    @Inject lateinit var tabReselectBus: TabReselectBus
    @Inject lateinit var placeRepository: PlaceRepository

    /** 실행 중 받은 장소 링크 보관함 — onCreate 에서 만들어 화면이 구성되기 전에 온 링크도 받는다 */
    private lateinit var placeLinks: PlaceLinkInbox

    /** 이 Activity 인스턴스에 적용된 앱 글자 크기 배율 (설정이 바뀌면 recreate 로 다시 적용) */
    private lateinit var appliedFontScale: FontScale

    /**
     * 앱 내 글자 크기 배율을 Activity 리소스 Configuration 에 적용한다.
     *
     * 이전에는 Compose 에서 LocalDensity 를 덮어썼는데, Dialog·Popup·ModalBottomSheet 는 별도
     * 윈도우의 ComposeView 가 LocalDensity 를 자기 Context 밀도로 다시 제공하므로 다이얼로그 안
     * 글자는 기본 크기 그대로였다(설정에서 "아주 크게"를 고른 바로 그 다이얼로그가 안 커졌다).
     * Configuration.fontScale 은 모든 윈도우가 같은 Context 에서 물려받아 빠지는 곳이 없다.
     * Hilt 주입은 onCreate 에서 일어나므로 여기서는 SharedPreferences 를 직접 읽는다.
     */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        appliedFontScale = FontScaleStore.readStored(newBase)
        // 델타 Configuration: fontScale 만 지정하고 나머지는 UNDEFINED 로 두어 시스템 값이 그대로 합쳐진다
        applyOverrideConfiguration(
            Configuration().apply {
                fontScale = newBase.resources.configuration.fontScale * appliedFontScale.factor
            },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        placeLinks = PlaceLinkInbox(this)
        // 긍정 시그널(길찾기·공유)이 쌓인 뒤의 앱 실행에서만 인앱 리뷰 요청 (Play 설치 빌드에서만 실제 노출).
        // 구성 변경에 의한 Activity 재생성에서는 다시 묻지 않는다.
        if (savedInstanceState == null) InAppReview.maybeAsk(this)
        // 새 버전 안내(유연 업데이트) — 받은 업데이트는 앱이 백그라운드로 갈 때 조용히 설치된다
        val inAppUpdate = InAppUpdate(this)
        if (savedInstanceState == null) inAppUpdate.checkOnLaunch()
        // 창 배경은 values(-night) 테마가 시스템 설정을 따른다 → 인앱에서 테마를 강제했으면 그 색으로 맞춘다
        when (themeStore.mode.value) {
            ThemeMode.LIGHT -> window.setBackgroundDrawableResource(R.color.window_bg_light)
            ThemeMode.DARK -> window.setBackgroundDrawableResource(R.color.window_bg_dark)
            ThemeMode.SYSTEM -> Unit
        }
        setContent {
            val themeMode by themeStore.mode.collectAsStateWithLifecycle()
            val darkTheme = when (themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            // 시스템바를 투명하게 두되, 아이콘 명암은 시스템이 아닌 "앱 테마"를 따르게 한다.
            // (인앱에서 라이트/다크를 강제해도 상태바 아이콘이 배경과 항상 대비됨)
            DisposableEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(
                        AndroidColor.TRANSPARENT,
                        AndroidColor.TRANSPARENT,
                    ) { darkTheme },
                    navigationBarStyle = SystemBarStyle.auto(
                        AndroidColor.TRANSPARENT,
                        AndroidColor.TRANSPARENT,
                    ) { darkTheme },
                )
                onDispose {}
            }
            PetMapTheme(darkTheme = darkTheme) {
                // 글자 크기 설정이 바뀌면 Configuration 을 다시 적용하기 위해 재생성한다
                // (시스템 글꼴 크기 변경과 같은 방식 — 화면 상태는 rememberSaveable 로 복원된다)
                val fontScale by fontScaleStore.scale.collectAsStateWithLifecycle()
                LaunchedEffect(fontScale) {
                    if (fontScale != appliedFontScale) recreate()
                }
                var showOnboarding by rememberSaveable {
                    mutableStateOf(!OnboardingPrefs.isCompleted(this@MainActivity))
                }
                if (showOnboarding) {
                    OnboardingScreen(onFinish = {
                        OnboardingPrefs.setCompleted(this@MainActivity)
                        showOnboarding = false
                    })
                } else {
                    PetMapApp(tabReselectBus, placeLinks) { placeRepository.currentPlaceId(it) }
                }
            }
        }
        // 광고 동의(UMP) 수집 → 동의되면 광고 SDK 초기화. 반드시 setContent 뒤, 첫 프레임 이후에 시작한다:
        // UMP 가 백그라운드 스레드에서 WebView·창 관련 초기화를 하는 동안 메인 스레드가 창 장식(decor)을
        // 만들면 content 컨테이너를 못 찾아 setContent 가 죽는다(새로 설치한 첫 실행에서 약 20% 재현).
        window.decorView.post { AdsConsent.gather(this) }
    }

    override fun onResume() {
        super.onResume()
        // 앞선 수집이 광고를 요청할 수 없는 채로 끝났으면(첫 실행 오프라인 등) 돌아올 때 다시 시도한다.
        // 이미 끝났거나 진행 중이면 아무것도 하지 않는다. 첫 프레임 뒤여야 하는 이유는 onCreate 의 주석 참고.
        window.decorView.post { AdsConsent.gather(this) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PetMapApp(
    tabReselectBus: TabReselectBus,
    placeLinks: PlaceLinkInbox,
    currentPlaceId: suspend (String) -> String,
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination

    HandleIncomingPlaceLinks(placeLinks, navController, currentPlaceId)

    // 상세·라이선스·"지도에서 보기"로 push 된 포커스 지도(별도 라우트) 등에서는 하단탭을 숨긴다.
    val showBottomBar = TopLevelDestination.entries.any { dest ->
        currentDestination?.hierarchy?.any { it.route == dest.route } == true
    }
    // 키보드가 올라오면 배너·하단탭을 감춘다. 검색 중에는 결과·최근 검색어를 보여줄 공간이
    // 우선인데, 셋을 모두 키보드 위에 쌓으면 목록 영역이 한 줄도 안 남는다.
    // isImeVisible: 인셋 높이(키보드 애니메이션 매 프레임 변함)가 아니라 표시 여부만 읽어, 키보드가 오르내리는
    // 동안 Scaffold·탭·NavHost 전체가 프레임마다 다시 구성되지 않게 한다
    val imeVisible = WindowInsets.isImeVisible

    Scaffold(
        // edge-to-edge(decorFitsSystemWindows=false)라 키보드가 콘텐츠·배너·하단탭을 덮는다.
        // Scaffold 전체를 올려 검색 중에도 목록과 하단탭이 가려지지 않게 한다.
        modifier = Modifier.fillMaxSize().imePadding(),
        // 상단 시스템바 인셋을 콘텐츠에 적용하지 않음 → 지도가 상태바 밑까지 풀블리드.
        // 각 화면이 필요 시 statusBarsPadding 으로 직접 처리한다.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            val barVisible = showBottomBar && !imeVisible
            Column {
                // 배너는 화면마다 두지 않고 여기 한 곳에, 그리고 **항상 컴포지션에** 둔다. 키보드가
                // 올라오거나 상세로 들어갈 때 조건 분기로 빼면 AdView 가 destroy 되고 돌아올 때
                // 새로 만들어 광고를 다시 요청한다(검색 한 번에 요청 3~4회). 숨길 때는 높이 0 + pause.
                BannerAd(visible = barVisible)
                if (barVisible) {
                    // 콘텐츠와 바를 또렷하게 분리하는 얇은 구분선
                    HorizontalDivider(
                        thickness = Dp.Hairline,
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ) {
                        TopLevelDestination.entries.forEach { dest ->
                            val selected =
                                currentDestination?.hierarchy?.any { it.route == dest.route } == true
                            NavigationBarItem(
                                selected = selected,
                                onClick = {
                                    if (selected) {
                                        // 재선택: 이동 대신 화면별 동작(맨 위로/재센터링)에 위임
                                        tabReselectBus.emit(dest.route)
                                    } else {
                                        navController.navigate(dest.route) {
                                            popUpTo(navController.graph.findStartDestination().id) {
                                                saveState = true
                                            }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    }
                                },
                                icon = {
                                    Icon(
                                        painter = painterResource(dest.iconRes),
                                        // 라벨이 이미 읽히므로 아이콘은 설명을 비운다 (TalkBack "지도, 지도" 중복 방지)
                                        contentDescription = null,
                                        tint = Color.Unspecified, // 컬러 일러스트 원본 색 유지
                                        modifier = Modifier
                                            .size(26.dp)
                                            // 비선택 de-emphasis. 0.5 는 다크 배경에서 대비가 부족했다
                                            .alpha(if (selected) 1f else 0.72f),
                                    )
                                },
                                label = { Text(stringResource(dest.labelRes)) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                ),
                            )
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        PetMapNavHost(
            navController = navController,
            tabReselects = tabReselectBus.events,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                // 가로 화면: 옆으로 간 내비게이션바(3버튼)·카메라 컷아웃 밑으로 카드 끝(하트 버튼)이 들어가지 않게.
                // 세로에서는 좌우 인셋이 0 이라 달라지는 것이 없다.
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        )
    }
}

/**
 * 실행 중(onNewIntent) 받은 장소 링크를 화면이 가져갈 때까지 들고 있는다.
 *
 * Activity 의 onCreate 에서 만든다. 리스너를 컴포지션 안에서 등록하면 받지 못하는 링크가 있다:
 *  - 백그라운드에서 프로세스가 회수된 뒤 링크를 누르면, 재생성된 Activity 에 onNewIntent 가 onResume 직전에 온다.
 *    컴포지션은 창에 붙은 뒤(첫 traversal)에야 만들어지므로 그때는 리스너가 아직 없다.
 *  - 첫 실행 온보딩 중에는 링크를 처리하는 화면(PetMapApp) 자체가 구성돼 있지 않다.
 */
internal class PlaceLinkInbox(activity: ComponentActivity) {
    /** 아직 열지 않은 장소 id. 화면이 열고 나서 null 로 되돌린다 */
    var pending by mutableStateOf<String?>(null)

    init {
        activity.addOnNewIntentListener { intent ->
            intent.data?.toString()?.let(Routes::placeIdFromDeepLink)?.let { pending = it }
        }
    }
}

/**
 * 앱 실행 중 받은 장소 링크를 상세로 연다 (콜드 스타트 링크는 NavHost 가 Activity 인텐트에서 직접 처리한다).
 * 그래프가 아직 없으면(첫 레이아웃 전) 링크를 보관했다가 준비되면 연다 — MainActivityDeepLinkTest 가 이 계약을 고정한다.
 */
@Composable
internal fun HandleIncomingPlaceLinks(
    links: PlaceLinkInbox,
    navController: NavController,
    /** 링크의 id 가 지금 데이터에서 가리키는 장소의 id (옛 공유 링크 → 지금 id). 모르면 받은 id 그대로 */
    currentPlaceId: suspend (String) -> String = { it },
) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    // 앱 실행 중 딥링크(https://kim2214.github.io/petmap/place?id=… 또는 petmap://place/{id}) 수신 → 상세로 push.
    // 콜드 스타트 딥링크는 NavHost 가 Activity 인텐트에서 자동 처리한다.
    // handleDeepLink 를 쓰지 않는다: 브라우저·메신저가 붙이는 FLAG_ACTIVITY_NEW_TASK 를 보면 CLEAR_TASK 로
    // Activity 를 재시작해 검색어·카메라·ViewModel 이 전부 사라지고, 아니어도 백스택을 지도→상세 합성 스택으로
    // 바꿔 보던 화면으로 돌아갈 수 없었다. 직접 navigate 하면 뒤로가기로 원래 화면에 복귀한다.
    //
    // 받은 링크는 바로 navigate 하지 않고 보관했다가 그래프가 준비된 뒤(백스택이 생긴 뒤) 연다. NavHost 는 Scaffold
    // 안쪽이라 첫 레이아웃에서야 그래프가 설정되는데, 리스너는 그보다 먼저 등록된다 — 잠금 화면 뒤에서 실행돼 아직
    // 한 번도 그려지지 않은 Activity 에 링크가 오면 "Navigation graph has not been set" 으로 죽었다.
    val pendingDeepLink = links.pending
    LaunchedEffect(pendingDeepLink, backStackEntry != null) {
        val placeId = pendingDeepLink ?: return@LaunchedEffect
        val current = navController.currentBackStackEntry ?: return@LaunchedEffect // 그래프 아직 — 준비되면 다시 돈다
        // 지금 보고 있는 상세와 같은 장소면 다시 열지 않는다. id 문자열만 비교하면 안 된다: 데이터 갱신 전에 공유된
        // 옛 링크와 지금 링크는 id 가 달라도 같은 장소라, 둘을 이어서 누르면 보던 상세가 새로 만들어졌다
        // (launchSingleTop 이라 쌓이지는 않지만 스크롤·펼친 운영시간·쓰던 메모가 사라진다).
        // (조회하는 동안 다른 링크가 오면 pending 이 바뀌어 이 효과가 취소되고 새 링크로 다시 돈다)
        val openId = current.arguments?.getString(Routes.DETAIL_ARG_ID)
            ?.takeIf { current.destination.route == Routes.DETAIL_PATTERN }
        val alreadyOpen = openId != null &&
            (openId == placeId || currentPlaceId(openId) == currentPlaceId(placeId))
        links.pending = null
        if (!alreadyOpen) navController.navigate(Routes.detail(placeId)) { launchSingleTop = true }
    }
}
