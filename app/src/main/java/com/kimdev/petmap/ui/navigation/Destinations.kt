package com.kimdev.petmap.ui.navigation

import android.net.Uri
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.kimdev.petmap.R

/** 앱 라우트 정의 */
object Routes {
    const val MAP = "map"
    /**
     * "지도에서 보기" 포커스 대상. 지도를 새 백스택 엔트리로 push 하면서 라우트 인자로 전달한다 —
     * 앱 스코프 버스로 넘기면 살아 있는 기존 지도 ViewModel 이 요청을 가로채 새 지도는 포커스되지
     * 않았다(그래서 popUpTo 로 상세를 날려야 했고 뒤로가기로 상세 복귀가 불가능했다).
     *
     * 탭의 지도(MAP)와 **다른 라우트**다. 같은 라우트의 선택 인자로 두면 하단탭 매칭이 포커스 지도를
     * "지도 탭"으로 인식해 탭이 보이고, 탭 전환의 popUpTo 가 포커스 지도에서 멈춰 스택이 꼬이며
     * 지도→상세→지도… 홉마다 MapViewModel 이 무한히 쌓였다.
     */
    const val MAP_ARG_FOCUS = "focus"
    const val MAP_FOCUS = "mapFocus"
    const val MAP_FOCUS_PATTERN = "$MAP_FOCUS?$MAP_ARG_FOCUS={$MAP_ARG_FOCUS}"
    const val LIST = "list"
    const val FAVORITE = "favorite"
    const val SETTINGS = "settings"
    const val LICENSES = "licenses"
    const val ONBOARDING = "onboarding"
    const val DETAIL = "detail"
    const val DETAIL_ARG_ID = "placeId"
    const val DETAIL_PATTERN = "$DETAIL/{$DETAIL_ARG_ID}"

    /**
     * placeId 는 `이름_위도_경도` 형태로 데이터에서 생성되므로 `/`·`?`·`#` 이 섞일 수 있다.
     * 인코딩하지 않으면 경로 패턴 매칭이 깨져 navigate 가 IllegalArgumentException 으로 크래시한다.
     * (Navigation 이 인자를 읽을 때 디코딩하므로 DetailViewModel 은 원본 문자열을 받는다)
     */
    fun detail(placeId: String) = "$DETAIL/${Uri.encode(placeId)}"

    /** 특정 장소를 비추는 지도 (상세 위에 push — 하단탭 없음, 뒤로가기로 상세 복귀) */
    fun mapFocused(placeId: String) = "$MAP_FOCUS?$MAP_ARG_FOCUS=${Uri.encode(placeId)}"

    /**
     * 구버전 공유 링크(커스텀 스킴). 이미 뿌려진 링크가 계속 열리도록 유지한다
     * (AndroidManifest 의 intent-filter 와 일치해야 함).
     */
    const val DETAIL_DEEP_LINK_PATTERN = "petmap://place/{$DETAIL_ARG_ID}"

    /**
     * HTTPS App Link. 미설치 기기에서도 브라우저로 안내 페이지가 열리고, 설치 기기에서는
     * assetlinks.json(kim2214.github.io/.well-known) 검증을 거쳐 앱이 바로 열린다.
     * 호스트·경로는 AndroidManifest 의 autoVerify intent-filter 및 GitHub Pages 의
     * petmap/place.html 과 일치해야 한다. 장소 id 는 경로가 아니라 쿼리로 싣는다 —
     * GitHub Pages 는 정적이라 임의 경로를 서빙할 수 없기 때문.
     */
    const val APP_LINK_HOST = "kim2214.github.io"
    const val APP_LINK_PATH = "/petmap/place"

    /**
     * 앱이 받는 App Link 경로 — AndroidManifest 의 intent-filter `android:path` 두 줄과 같아야 한다.
     * GitHub Pages 는 place.html 을 `/petmap/place` 와 `/petmap/place.html` 양쪽으로 서빙하므로 둘 다 받는다.
     */
    val APP_LINK_PATHS = setOf(APP_LINK_PATH, "$APP_LINK_PATH.html")
    const val DETAIL_APP_LINK_PATTERN = "https://$APP_LINK_HOST$APP_LINK_PATH?id={$DETAIL_ARG_ID}"

    /** 같은 페이지의 `.html` 주소 — 콜드 스타트 링크는 NavHost 가 패턴으로 받으므로 따로 등록한다 */
    const val DETAIL_APP_LINK_HTML_PATTERN = "https://$APP_LINK_HOST$APP_LINK_PATH.html?id={$DETAIL_ARG_ID}"

    /** 공유 텍스트에 넣는 상세 링크 (HTTPS App Link). */
    fun detailDeepLink(placeId: String) = "https://$APP_LINK_HOST$APP_LINK_PATH?id=${Uri.encode(placeId)}"

    /**
     * 상세 딥링크(HTTPS App Link 또는 구버전 petmap:// 스킴)에서 장소 id 를 꺼낸다. 우리 링크가 아니면 null.
     *
     * 앱 실행 중 수신한 인텐트를 NavController.handleDeepLink 에 넘기지 않고 직접 상세로 navigate 하기 위한
     * 파서다 — handleDeepLink 는 외부 앱이 붙이는 FLAG_ACTIVITY_NEW_TASK 를 보면 CLEAR_TASK 로 Activity 를
     * 통째로 재시작하고, 아니어도 백스택을 합성 스택(지도→상세)으로 갈아치워 보던 화면으로 돌아갈 수 없었다.
     * android.net.Uri 가 아닌 java.net.URI 를 써서 JVM 단위 테스트로 고정한다.
     */
    fun placeIdFromDeepLink(url: String): String? {
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return null
        return when {
            uri.scheme.equals("https", ignoreCase = true) && uri.host.equals(APP_LINK_HOST, ignoreCase = true) &&
                uri.path in APP_LINK_PATHS ->
                uri.rawQuery?.split('&')?.firstNotNullOfOrNull { pair ->
                    val (k, v) = pair.split('=', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
                    if (k == "id") runCatching { java.net.URLDecoder.decode(v, "UTF-8") }.getOrNull() else null
                }
            uri.scheme.equals("petmap", ignoreCase = true) && uri.host == "place" ->
                uri.path?.removePrefix("/")
            else -> null
        }?.takeIf { it.isNotBlank() }
    }
}

/** 하단 탭 항목. 컬러 일러스트 아이콘(브랜드 커스텀)을 사용. */
enum class TopLevelDestination(
    val route: String,
    @StringRes val labelRes: Int,
    @DrawableRes val iconRes: Int,
) {
    MAP(Routes.MAP, R.string.nav_map, R.drawable.ic_nav_map),
    LIST(Routes.LIST, R.string.nav_list, R.drawable.ic_nav_list),
    FAVORITE(Routes.FAVORITE, R.string.nav_favorite, R.drawable.ic_nav_favorite),
    SETTINGS(Routes.SETTINGS, R.string.nav_settings, R.drawable.ic_nav_settings),
}
