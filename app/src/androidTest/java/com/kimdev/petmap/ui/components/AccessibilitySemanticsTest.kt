package com.kimdev.petmap.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kimdev.petmap.domain.model.PetInfo
import com.kimdev.petmap.domain.model.Place
import com.kimdev.petmap.domain.model.PlaceCategory
import com.kimdev.petmap.ui.settings.SettingRow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 스크린 리더가 읽는 내용(시맨틱)의 계약 — 눈으로는 안 보여 회귀를 알아채기 어렵다. */
@RunWith(AndroidJUnit4::class)
class AccessibilitySemanticsTest {

    @get:Rule
    val compose = createComposeRule()

    private fun place(name: String, favorite: Boolean) = Place(
        id = name,
        name = name,
        category = PlaceCategory.CAFE,
        roadAddress = "서울특별시 중구 세종대로 110",
        lotAddress = "",
        lat = 37.5665,
        lng = 126.9780,
        phone = null,
        operatingTime = null,
        closedDays = null,
        homepage = null,
        petInfo = PetInfo(null, null, indoorAllowed = null, outdoorAllowed = null),
        isFavorite = favorite,
    )

    @Test
    fun placeCardHeart_isReadWithPlaceName_andStillToggles() {
        var favorite by mutableStateOf(false)
        var toggles = 0
        compose.setContent {
            PlaceCard(
                place = place("행복카페", favorite),
                onClick = {},
                onToggleFavorite = { toggles++; favorite = !favorite },
            )
        }

        // 목록에서는 하트가 카드마다 있어 "즐겨찾기 추가"만으로는 어느 장소인지 알 수 없다
        compose.onNodeWithContentDescription("행복카페 즐겨찾기 추가").assertHasClickAction().performClick()
        assertEquals(1, toggles)
        compose.onNodeWithContentDescription("행복카페 즐겨찾기 해제").assertHasClickAction()
    }

    @Test
    fun settingRowWithChangingSubtitle_isLiveRegion_plainRowIsNot() {
        var subtitle by mutableStateOf("확인 중")
        compose.setContent {
            androidx.compose.foundation.layout.Column {
                SettingRow(Icons.Filled.CloudDownload, "새 데이터 확인", subtitle = subtitle, onClick = {}, announceChanges = true)
                SettingRow(Icons.Filled.CloudDownload, "버전", subtitle = "1.0")
            }
        }
        val polite = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        val notLive = SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion)

        // 누르는 줄 전체가 한 노드로 읽히므로 그 노드가 live region 이어야 바뀐 설명이 읽힌다
        compose.onNodeWithText("새 데이터 확인").assert(polite).assertHasClickAction()
        compose.onNodeWithText("버전", useUnmergedTree = true).assert(notLive)

        subtitle = "최신 데이터예요"
        compose.onNodeWithText("최신 데이터예요").assert(polite)
    }
}
