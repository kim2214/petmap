package com.kimdev.petmap.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import com.kimdev.petmap.domain.model.PlaceCategory
import com.kimdev.petmap.ui.components.markerColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 작은 글자색이 WCAG AA(4.5:1)를 넘는지 — 색을 바꿀 때 대비가 다시 무너지는 것을 막는다 */
class ContrastTest {
    @Test fun `대비 비율 계산`() {
        assertEquals(21f, contrastRatio(Color.Black, Color.White), 0.01f)
        assertEquals(1f, contrastRatio(Color.White, Color.White), 0.01f)
    }

    @Test fun `라이트 테마의 primary 는 글자색으로 AA`() {
        // 카드·배경, 내비게이션 바·시트(Container 단계), 다이얼로그(ContainerHigh) 위의 텍스트 버튼·선택 글자
        listOf(CardSurface, Cream, ContainerLow, Container, ContainerHigh).forEach { surface ->
            assertTrue("$surface ${contrastRatio(GreenStrong, surface)}", contrastRatio(GreenStrong, surface) >= 4.5f)
        }
    }

    @Test fun `라이트 테마의 primary 는 흰 글자를 얹는 면으로 AA`() {
        // 버튼, 상세의 "영업중" 알약·주 액션, 지도의 "이 지역에서 다시 검색"
        assertTrue(contrastRatio(Color.White, GreenStrong) >= 4.5f)
        // 원래 브랜드 그린을 primary 로 되돌리면 안 되는 이유
        assertTrue(contrastRatio(Color.White, Green40) < 4.5f)
    }

    @Test fun `다크 테마의 primary 는 얹는 글자색과 AA`() {
        assertTrue(contrastRatio(Color(0xFF003914), GreenDark) >= 4.5f)
    }

    @Test fun `다크 테마의 primary 는 그대로 AA`() {
        assertTrue(contrastRatio(GreenDark, NightSurface) >= 4.5f)
        assertTrue(contrastRatio(GreenDark, NightBg) >= 4.5f)
    }

    @Test fun `카테고리 태그 글자색 - 모든 카테고리가 옅은 틴트 위에서 AA`() {
        PlaceCategory.entries.forEach { category ->
            // CategoryVisuals 의 softColor(라이트 16%·다크 22%)·color(다크는 흰색 쪽 28%)와 같은 식
            val lightTint = category.markerColor.copy(alpha = 0.16f).compositeOver(CardSurface)
            val light = readableOn(lightTint, category.markerColor, toward = Color.Black)
            assertTrue("$category 라이트 ${contrastRatio(light, lightTint)}", contrastRatio(light, lightTint) >= 4.5f)

            val darkBase = lerp(category.markerColor, Color.White, 0.28f)
            val darkTint = darkBase.copy(alpha = 0.22f).compositeOver(NightSurface)
            val dark = readableOn(darkTint, darkBase, toward = Color.White)
            assertTrue("$category 다크 ${contrastRatio(dark, darkTint)}", contrastRatio(dark, darkTint) >= 4.5f)
        }
    }

    @Test fun `이미 충분한 색은 건드리지 않는다`() {
        assertEquals(Color.Black, readableOn(Color.White, Color.Black, toward = Color.Black))
    }
}
