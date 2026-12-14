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

    @Test fun `라이트 테마의 브랜드 글자색은 흰 카드와 배경 위에서 AA`() {
        assertTrue(contrastRatio(GreenText, CardSurface) >= 4.5f)
        assertTrue(contrastRatio(GreenText, Cream) >= 4.5f)
        // Green40 을 글자색으로 되돌리면 안 되는 이유
        assertTrue(contrastRatio(Green40, CardSurface) < 4.5f)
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
