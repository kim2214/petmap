package com.kimdev.petmap.ui.theme

import androidx.compose.ui.graphics.Color

// ===== 브랜드: 밝은 원색 그린 + 화이트 (시안 v2) =====

// Light
val Green40 = Color(0xFF22A75A)          // primary (선명한 잎사귀 그린)
// 흰 배경 위 작은 글자용 그린. Green40 은 흰색과 3.1:1 이라 본문 크기 글자(영업중 뱃지·섹션 제목)에는
// WCAG AA(4.5:1)에 못 미친다 — 이 색은 흰색 5.2:1, Cream 배경 4.9:1. 버튼·칩 같은 면에는 Green40 을 그대로 쓴다.
val GreenText = Color(0xFF177D43)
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
