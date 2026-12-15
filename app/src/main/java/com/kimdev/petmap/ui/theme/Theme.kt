package com.kimdev.petmap.ui.theme

import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.material3.ColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = GreenStrong,
    onPrimary = Color.White,
    primaryContainer = GreenContainer,
    onPrimaryContainer = OnGreenContainer,
    secondary = Sage,
    onSecondary = Color.White,
    secondaryContainer = SageContainer,
    onSecondaryContainer = OnSageContainer,
    tertiary = Teal,
    onTertiary = Color.White,
    tertiaryContainer = TealContainer,
    background = Cream,
    onBackground = OnLight,
    surface = CardSurface,
    onSurface = OnLight,
    surfaceVariant = WarmVariant,
    onSurfaceVariant = OnWarmVariant,
    outline = OutlineLight,
    outlineVariant = OutlineVariantLight,
    surfaceContainerLowest = CardSurface,
    surfaceContainerLow = ContainerLow,
    surfaceContainer = Container,
    surfaceContainerHigh = ContainerHigh,
    surfaceContainerHighest = ContainerHighest,
    inverseSurface = InverseSurfaceLight,
    inverseOnSurface = InverseOnSurfaceLight,
    inversePrimary = GreenDark,
)

private val DarkColors = darkColorScheme(
    primary = GreenDark,
    onPrimary = Color(0xFF003914),
    primaryContainer = GreenContainerDark,
    onPrimaryContainer = GreenContainer,
    secondary = SageDark,
    onSecondary = Color(0xFF24341F),
    secondaryContainer = Color(0xFF374B33),
    onSecondaryContainer = SageContainer,
    tertiary = TealDark,
    onTertiary = Color(0xFF00363A),
    tertiaryContainer = Color(0xFF1E4D4F),
    onTertiaryContainer = TealContainer,
    background = NightBg,
    onBackground = Color(0xFFE3E3DB),
    surface = NightSurface,
    onSurface = Color(0xFFE3E3DB),
    surfaceVariant = NightVariant,
    onSurfaceVariant = OnNightVariant,
    outline = OutlineDark,
    outlineVariant = OutlineVariantDark,
    surfaceContainerLowest = NightBg,
    surfaceContainerLow = NightContainerLow,
    surfaceContainer = NightContainer,
    surfaceContainerHigh = NightContainerHigh,
    surfaceContainerHighest = NightContainerHighest,
    inverseSurface = InverseSurfaceDark,
    inverseOnSurface = InverseOnSurfaceDark,
    inversePrimary = Green40,
)

/**
 * 앱에 실제 적용된 다크 여부. 설정에서 라이트/다크를 강제할 수 있으므로
 * `isSystemInDarkTheme()` 이나 배경 luminance 추정 대신 이 값을 쓴다.
 */
val LocalIsDarkTheme = staticCompositionLocalOf { false }

/**
 * 브랜드 그린/크림 테마. 디바이스 다이내믹 컬러 대신 브랜드 색을 항상 적용한다.
 */
@Composable
fun PetMapTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = Typography,
    ) {
        // 스타일을 지정하지 않은 Text 도 나눔스퀘어라운드를 쓰도록 전역 기본값 제공
        CompositionLocalProvider(
            LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = NanumSquareRound),
            LocalIsDarkTheme provides darkTheme,
            content = content,
        )
    }
}

/**
 * 배경 위에 직접 얹는 작은 브랜드색 글자("영업중", 섹션 제목). 지금은 두 테마 모두 primary 가 글자색으로
 * AA 를 넘어 그대로 쓴다(ContrastTest 가 지킨다) — primary 를 다시 밝히면 여기서 글자용 색을 따로 줘야 한다.
 */
val ColorScheme.primaryText: Color
    @Composable get() = primary

/** WCAG 대비 비율 (1.0 ~ 21.0) */
fun contrastRatio(a: Color, b: Color): Float {
    val (hi, lo) = a.luminance().let { la -> b.luminance().let { lb -> if (la >= lb) la to lb else lb to la } }
    return (hi + 0.05f) / (lo + 0.05f)
}

/**
 * [color] 를 [background] 위 글자색으로 쓸 수 있게 [toward](라이트는 검정, 다크는 흰색) 쪽으로 조금씩 민다.
 * 대비 [minRatio] 를 넘는 첫 단계에서 멈추므로 원래 색조는 최대한 남는다.
 */
fun readableOn(background: Color, color: Color, toward: Color, minRatio: Float = 4.5f): Color {
    var step = 0
    var result = color
    while (contrastRatio(result, background) < minRatio && step < 20) {
        step++
        result = lerp(color, toward, step * 0.05f)
    }
    return result
}
