package com.kimdev.petmap.ui.common

import android.Manifest
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.LaunchedEffect
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import android.content.Context
import android.content.pm.PackageManager
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.MultiplePermissionsState
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberMultiplePermissionsState
import com.naver.maps.map.LocationSource
import com.naver.maps.map.location.FusedLocationSource
import com.kimdev.petmap.core.util.openAppSettings
import com.kimdev.petmap.ui.components.LocationSettingsDialog

/**
 * 위치 권한 요청 상태머신 (지도·목록 공용).
 *
 * 두 화면이 각자 들고 있던 동일한 분기 — "허용됨 / 시스템에 요청 / 영구 거부면 설정 안내 다이얼로그" — 와 그에 딸린
 * 상태(한 번 물었는지, 다이얼로그 표시)를 한 곳에 모은다.
 * 다이얼로그는 [rememberLocationPermission] 이 직접 그리므로 화면은 [request] 만 호출하면 된다.
 */
@OptIn(ExperimentalPermissionsApi::class)
@Stable
class LocationPermissionController internal constructor(
    private val permissions: MultiplePermissionsState,
    private val requestedOnce: () -> Boolean,
    private val markRequested: () -> Unit,
    private val showSettingsDialog: () -> Unit,
) {
    /**
     * 정밀(FINE)·대략(COARSE) 중 하나라도 허용되면 위치 기능을 쓸 수 있다.
     * Android 12+ 의 "대략적인 위치" 선택은 COARSE 만 허용하므로, 둘 다를 요구하면 그 사용자는
     * 파란 점도 못 보고 FAB 를 눌러도 요청만 반복된다. FusedLocation 은 COARSE 만으로도 동작한다.
     */
    val granted: Boolean get() = permissions.permissions.any { it.status.isGranted }

    /**
     * 진행 중인 [request] 가 "영구 거부일 수도 있는" 상태에서 나갔는지. 그 요청이 거부로 끝나고 그때도 설명 불가면
     * 시스템이 창 없이 곧바로 거부한 것(영구 거부)으로 보고 설정 안내를 띄운다([onResult]).
     */
    private var mayBePermanentlyDenied = false

    /**
     * 시스템 요청이 나가 결과를 기다리는 중. 창이 뜨기 전에 버튼을 한 번 더 누르면 겹친 요청이 되는데, 시스템은
     * 겹친 요청에 곧바로 "거부"를 돌려준다 — 그걸 영구 거부로 읽어 진짜 시스템 창 뒤에 설정 안내를 띄우게 된다.
     */
    private var inFlight = false

    /**
     * 사용자가 위치 기능을 명시적으로 눌렀을 때. 이미 허용됐으면 아무것도 하지 않는다
     * (호출 측이 granted 를 먼저 보고 기능을 실행한다).
     *
     * 허용이 아니면 **항상 시스템에 요청한다.** "물은 적 있고 설명 불가"만으로는 영구 거부인지 알 수 없다 —
     * "이번만 허용"이 만료된 뒤나 사용자가 시스템 설정에서 "항상 확인"으로 되돌린 뒤에도 같은 모습인데, 그때는
     * 시스템 창이 다시 뜬다. 미리 영구 거부로 단정해 설정 안내만 보여 주면 그 사용자는 앱 안에서 허용할 길이 없다.
     * 진짜 영구 거부면 시스템이 창 없이 곧바로 거부 결과를 돌려주고, 그때 설정 안내를 띄운다([onResult]).
     *
     * @return 시스템에 요청했으면 true — 결과 콜백(onResult)이 반드시 온다(영구 거부면 곧바로 거부로).
     *   이미 허용돼 요청하지 않았으면 false.
     */
    fun request(): Boolean {
        if (granted) return false
        if (inFlight) return true // 이미 묻는 중 — 그 결과가 온다
        mayBePermanentlyDenied = requestedOnce() && !permissions.shouldShowRationale
        markRequested()
        inFlight = true
        permissions.launchMultiplePermissionRequest()
        return true
    }

    /**
     * 시스템 권한 요청의 결과. [request] 가 영구 거부일 수 있는 상태에서 나갔고, 거부로 끝난 지금도 설명 불가면
     * 설정 안내를 띄운다. 방금 창에서 직접 거부한 경우(첫 거부는 설명 가능으로 바뀐다)나 첫 요청에는 띄우지 않는다.
     */
    internal fun onResult(granted: Boolean) {
        inFlight = false
        val suspected = mayBePermanentlyDenied
        mayBePermanentlyDenied = false
        if (!granted && suspected && !permissions.shouldShowRationale) showSettingsDialog()
    }

    /**
     * 첫 진입 시 1회 자동 요청. "한 번 물었음"은 앱 단위(SharedPreferences)로 남겨, 거부 후 탭 전환·회전은
     * 물론 "지도에서 보기"로 push 된 포커스 지도(별도 백스택 엔트리)나 다음 콜드 스타트에서도 다시 묻지 않는다.
     * Android 11+ 는 두 번째 거부를 영구 거부로 보므로, 자동 요청이 두 번 뜨면 그것만으로 권한이 막힌다.
     * 영구 거부 상태에서는 다이얼로그를 띄우지 않는다.
     *
     * 온보딩 마지막 장의 "시작하기"도 이 경로를 쓴다 — 온보딩에서 물었으면 곧바로 뜨는 지도가 또 묻지 않고,
     * 이미 한 번 물은 뒤 "온보딩 다시 보기"에서는 다시 묻지 않는다.
     *
     * @return 시스템 권한 다이얼로그를 띄웠으면 true (결과는 onResult 로 온다). 이미 허용됐거나 물은 적이 있으면 false.
     */
    fun requestOnFirstEntry(): Boolean {
        if (granted || requestedOnce()) return false
        markRequested()
        inFlight = true
        permissions.launchMultiplePermissionRequest()
        return true
    }
}

/**
 * @param settingsMessage 영구 거부 시 설정 안내 다이얼로그 문구 (화면별 맥락)
 * @param onResult 시스템 권한 다이얼로그 결과 콜백 (granted 여부)
 */
@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun rememberLocationPermission(
    settingsMessage: String,
    onResult: (granted: Boolean) -> Unit = {},
): LocationPermissionController {
    val context = LocalContext.current
    // 자동 요청을 이미 했는지는 앱 단위로 기억한다(SharedPreferences). rememberSaveable 만으로는 화면(백스택
    // 엔트리)마다 초기화돼 포커스 지도·콜드 스타트에서 또 묻고, 두 번째 거부가 영구 거부가 된다.
    // 화면마다 사본을 두지 않고 매번 prefs 를 읽는다 — 사본을 두면 다른 화면(온보딩 다시 보기)이 물은 것을
    // 백스택에 남아 있던 지도가 모르고 돌아왔을 때 또 묻는다. prefs 는 메모리에 올라 있어 읽기가 싸다.
    val prefs = remember(context) { context.getSharedPreferences(PERMISSION_PREFS, Context.MODE_PRIVATE) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    // 결과 콜백이 컨트롤러보다 먼저 만들어져야 해서, 콜백은 이 칸을 거쳐 지금 컨트롤러를 부른다
    val controllerRef = remember { ControllerRef() }
    val permissions = rememberMultiplePermissionsState(
        listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
    ) { results ->
        val granted = results.values.any { it }
        controllerRef.value?.onResult(granted) // 영구 거부면 설정 안내
        onResult(granted)
    }

    if (showSettingsDialog) {
        LocationSettingsDialog(
            message = settingsMessage,
            onOpenSettings = { context.openAppSettings() },
            onDismiss = { showSettingsDialog = false },
        )
    }

    return remember(permissions) {
        LocationPermissionController(
            permissions = permissions,
            requestedOnce = { prefs.getBoolean(KEY_ASKED_ONCE, false) },
            markRequested = { prefs.edit { putBoolean(KEY_ASKED_ONCE, true) } },
            showSettingsDialog = { showSettingsDialog = true },
        )
    }.also { controllerRef.value = it }
}

private class ControllerRef {
    var value: LocationPermissionController? = null
}

/**
 * 네이버 지도 위치 소스(파란 점·Follow). 권한 판정을 [LocationPermissionController.granted] 와 같은
 * 기준(FINE 또는 COARSE 하나라도 허용)으로 맞춘 구현.
 *
 * 라이브러리의 rememberFusedLocationSource 는 allPermissionsGranted 를 요구해 COARSE 만 허용한
 * 사용자에게 Follow 진입마다 시스템 권한 요청을 다시 띄웠다. 권한 요청 자체도 컨트롤러로 위임해
 * 영구 거부 시 설정 안내 다이얼로그가 뜨게 한다.
 */
@Composable
fun rememberLocationSource(controller: LocationPermissionController): LocationSource {
    val context = LocalContext.current
    val source = remember(context, controller) {
        object : FusedLocationSource(context) {
            override fun hasPermissions(): Boolean = context.hasAnyLocationPermission()
            override fun onPermissionRequest() {
                controller.request()
            }
        }
    }
    // 권한이 (방금) 허용되면 대기 중이던 활성화를 이어간다
    val granted = controller.granted
    LaunchedEffect(source, granted) {
        if (granted) source.onPermissionGranted()
    }
    return source
}

private const val PERMISSION_PREFS = "location_permission"
private const val KEY_ASKED_ONCE = "asked_once"

private fun Context.hasAnyLocationPermission(): Boolean =
    listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION).any {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }
