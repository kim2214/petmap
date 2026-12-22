package com.kimdev.petmap.ui.common

import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.MultiplePermissionsState
import com.google.accompanist.permissions.PermissionState
import com.google.accompanist.permissions.PermissionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 위치 권한 상태머신: 허용이 아니면 항상 시스템에 묻고, 설정 안내는 시스템이 창 없이 거부한 경우(영구 거부)에만 띄운다.
 * "물은 적 있고 설명 불가"는 "이번만 허용" 만료 뒤에도 같은 모습이라, 묻기 전에 영구 거부로 단정하면 안 된다.
 */
@OptIn(ExperimentalPermissionsApi::class)
class LocationPermissionControllerTest {

    private val state = FakePermissions()
    private var asked = false
    private var settingsDialogs = 0
    private val controller = LocationPermissionController(
        permissions = state,
        requestedOnce = { asked },
        markRequested = { asked = true },
        showSettingsDialog = { settingsDialogs++ },
    )

    /** 시스템이 요청에 답한다: 화면의 결과 콜백과 같은 순서로 상태를 바꾼 뒤 컨트롤러에 알린다 */
    private fun systemAnswers(granted: Boolean, rationaleAfter: Boolean = false) {
        state.granted = granted
        state.rationale = rationaleAfter
        controller.onResult(granted)
    }

    @Test
    fun granted_requestsNothing() {
        state.granted = true

        assertFalse(controller.request())

        assertEquals(0, state.launches)
        assertEquals(0, settingsDialogs)
    }

    @Test
    fun firstRequest_denied_showsNoSettingsDialog() {
        assertTrue(controller.request())
        systemAnswers(granted = false, rationaleAfter = true)

        assertEquals(1, state.launches)
        assertTrue(asked)
        assertEquals(0, settingsDialogs)
    }

    @Test
    fun firstRequest_dismissedWithoutAnswer_showsNoSettingsDialog() {
        // 창 밖을 눌러 닫으면 거부지만 설명 가능으로 바뀌지 않는다 — 첫 요청을 영구 거부로 보면 안 된다
        controller.request()
        systemAnswers(granted = false, rationaleAfter = false)

        assertEquals(0, settingsDialogs)
    }

    @Test
    fun secondDenialInDialog_showsNoSettingsDialog() {
        // 한 번 거부해 설명 가능 상태 → 다시 물었고 창에서 또 거부(이제 영구 거부). 방금 창을 본 사용자에게 또 띄우지 않는다
        asked = true
        state.rationale = true

        assertTrue(controller.request())
        systemAnswers(granted = false, rationaleAfter = false)

        assertEquals(1, state.launches)
        assertEquals(0, settingsDialogs)
    }

    @Test
    fun permanentlyDenied_stillAsksSystem_thenShowsSettingsDialog() {
        asked = true // 설명 불가 + 물은 적 있음

        assertTrue(controller.request()) // 결과 콜백이 오므로 호출 측은 대기해도 된다
        assertEquals(1, state.launches)
        assertEquals(0, settingsDialogs) // 시스템 답을 보기 전에는 단정하지 않는다

        systemAnswers(granted = false) // 창 없이 곧바로 거부
        assertEquals(1, settingsDialogs)
    }

    @Test
    fun oneTimeGrantExpired_systemDialogCanGrantAgain() {
        // "이번만 허용" 만료 뒤: 권한 없음 + 설명 불가 + 물은 적 있음 — 영구 거부와 같은 모습이지만 시스템 창이 뜬다
        asked = true

        assertTrue(controller.request())
        systemAnswers(granted = true)

        assertEquals(1, state.launches)
        assertEquals(0, settingsDialogs)
        assertTrue(controller.granted)
    }

    @Test
    fun oneTimeGrantExpired_deniedInDialog_showsNoSettingsDialog() {
        asked = true

        controller.request()
        systemAnswers(granted = false, rationaleAfter = true) // 창에서 직접 거부 → 설명 가능으로 바뀐다

        assertEquals(0, settingsDialogs)
    }

    @Test
    fun settingsDialog_isShownOncePerRequest() {
        asked = true
        controller.request()
        systemAnswers(granted = false)

        controller.onResult(false) // 다른 경로(첫 진입 자동 요청 등)의 결과가 뒤따라와도 다시 띄우지 않는다

        assertEquals(1, settingsDialogs)
    }

    @Test
    fun doubleTapBeforeDialogAppears_asksSystemOnce() {
        // 겹친 요청에 시스템은 곧바로 "거부"를 돌려준다 → 영구 거부로 읽혀 진짜 창 뒤에 설정 안내가 뜬다
        asked = true

        assertTrue(controller.request())
        assertTrue(controller.request()) // 결과를 기다리는 중 — 다시 묻지 않지만 결과는 온다

        assertEquals(1, state.launches)
        systemAnswers(granted = true)
        assertEquals(0, settingsDialogs)
    }

    @Test
    fun afterResult_canAskAgain() {
        asked = true
        controller.request()
        systemAnswers(granted = false, rationaleAfter = true)

        assertTrue(controller.request())

        assertEquals(2, state.launches)
    }

    @Test
    fun tapWhileFirstEntryRequestIsShowing_doesNotAskAgain() {
        assertTrue(controller.requestOnFirstEntry())

        assertTrue(controller.request())

        assertEquals(1, state.launches)
    }

    @Test
    fun requestOnFirstEntry_asksOnce_andNeverShowsSettingsDialog() {
        assertTrue(controller.requestOnFirstEntry())
        systemAnswers(granted = false, rationaleAfter = true)

        assertFalse(controller.requestOnFirstEntry())
        assertEquals(1, state.launches)
        assertEquals(0, settingsDialogs)
    }

    @Test
    fun requestOnFirstEntry_whenPermanentlyDenied_doesNothing() {
        asked = true

        assertFalse(controller.requestOnFirstEntry())

        assertEquals(0, state.launches)
        assertEquals(0, settingsDialogs)
    }

    @Test
    fun coarseOnly_countsAsGranted() {
        state.fineGranted = false
        state.granted = true

        assertTrue(controller.granted)
        assertFalse(controller.request())
    }

    private class FakePermissions : MultiplePermissionsState {
        var granted = false
        var fineGranted = true
        var rationale = false
        var launches = 0

        private fun status(isGranted: Boolean): PermissionStatus =
            if (isGranted) PermissionStatus.Granted else PermissionStatus.Denied(rationale)

        private fun permission(name: String, isGranted: () -> Boolean) = object : PermissionState {
            override val permission = name
            override val status get() = status(isGranted())
            override fun launchPermissionRequest() = Unit
        }

        override val permissions: List<PermissionState> = listOf(
            permission("FINE") { granted && fineGranted },
            permission("COARSE") { granted },
        )
        override val revokedPermissions get() = permissions.filter { it.status != PermissionStatus.Granted }
        override val allPermissionsGranted get() = revokedPermissions.isEmpty()
        override val shouldShowRationale get() = rationale
        override fun launchMultiplePermissionRequest() {
            launches++
        }
    }
}
