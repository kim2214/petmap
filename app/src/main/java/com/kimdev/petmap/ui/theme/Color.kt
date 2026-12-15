package com.kimdev.petmap.ui.theme

import androidx.compose.ui.graphics.Color

// ===== 브랜드: 밝은 원색 그린 + 화이트 (시안 v2) =====

// Light
// 원래의 브랜드 그린(선명한 잎사귀 그린). 흰색과 3.1:1 이라 흰 글자를 얹는 면(버튼·"영업중" 알약)으로도,
// 흰 배경 위 글자색(텍스트 버튼·선택된 탭)으로도 WCAG AA(4.5:1)에 못 미친다 → 라이트 테마의 primary 로는
// 쓰지 않고, 어두운 배경 위 강조색(다크 테마의 inversePrimary)으로만 남긴다.
val Green40 = Color(0xFF22A75A)
// 라이트 테마 primary. Green40 과 같은 색조를 어둡게 한 것으로, 면과 글자 양쪽에서 AA 를 넘는다:
// 흰 글자를 얹으면 5.4:1, 글자색으로는 흰 카드 5.4 · Cream 배경 5.1 · 다이얼로그 표면(ContainerHigh) 4.5.
val GreenStrong = Color(0xFF167A41)
val GreenContainer = Color(0xFFCFEFD7)   // primaryContainer (연한 그린)
val OnGreenContainer = Color(0xFF06371A)
val Sage = Color(0xFF3F8C56)             // secondary (조금 진한 그린)
val SageContainer = Color(0xFFDDF1E1)
val OnSageContainer = Color(0xFF0C2916)
val Teal = Color(0xFF18A89B)             // tertiary (청록 포인트)
val TealContainer = Color(0xFFBDEFE8)

val Cream = Color(0xFFF6FBF7)            // background (거의 화이트, 살짝 그린 틴트)
val CardSurface = Color(0xFFFFFFFF)      // surface (카드: 순수 화이트)
val WarmVariant = Color(0xFFE7F0E9)      // surfaceVariant (연한 그린그레이)
val OnWarmVariant = Color(0xFF414A43)
val OutlineLight = Color(0xFF8DA394)
val OutlineVariantLight = Color(0xFFC6D4C9) // 구분선 등 저강조 라인
val OnLight = Color(0xFF1A1C1A)

// Light: 다이얼로그·시트 등 컨테이너 표면 단계 (미지정 시 M3 기본 보라 톤이 노출된다)
val ContainerLow = Color(0xFFF0F6F1)
val Container = Color(0xFFEAF1EB)
val ContainerHigh = Color(0xFFE4EDE6)
val ContainerHighest = Color(0xFFDEE8E0)

// Light: 스낵바 등 반전 표면
val InverseSurfaceLight = Color(0xFF2D322E)
val InverseOnSurfaceLight = Color(0xFFEFF2EC)

// Dark
val GreenDark = Color(0xFF6FDB91)
val GreenContainerDark = Color(0xFF1A6336)
val SageDark = Color(0xFFAFD9BB)
val TealDark = Color(0xFF82D6CC)
val NightBg = Color(0xFF0F1511)
val NightSurface = Color(0xFF18211B)
val NightVariant = Color(0xFF3D4A41)
val OnNightVariant = Color(0xFFBFCBC1)
val OutlineDark = Color(0xFF87988C)
val OutlineVariantDark = Color(0xFF3D4A41)

// Dark: 컨테이너 표면 단계 (NightBg 기준으로 단계별 밝기 상승)
val NightContainerLow = Color(0xFF161E18)
val NightContainer = Color(0xFF1A241D)
val NightContainerHigh = Color(0xFF242F26)
val NightContainerHighest = Color(0xFF2F3A30)

// Dark: 반전 표면
val InverseSurfaceDark = Color(0xFFE0E5DE)
val InverseOnSurfaceDark = Color(0xFF2D322E)
