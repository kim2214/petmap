package com.kimdev.petmap.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoutesTest {

    @Test
    fun `HTTPS App Link 에서 장소 id 를 디코딩해 꺼낸다`() {
        assertEquals(
            "행복카페_37.5_127.0",
            Routes.placeIdFromDeepLink("https://kim2214.github.io/petmap/place?id=%ED%96%89%EB%B3%B5%EC%B9%B4%ED%8E%98_37.5_127.0"),
        )
        // 다른 쿼리가 앞에 있어도, 값에 '/' 가 섞여 있어도 id 만 꺼낸다
        assertEquals("a/b?c", Routes.placeIdFromDeepLink("https://kim2214.github.io/petmap/place?utm=x&id=a%2Fb%3Fc"))
    }

    @Test
    fun `place html 주소도 같은 페이지라 읽는다`() {
        assertEquals("abc", Routes.placeIdFromDeepLink("https://kim2214.github.io/petmap/place.html?id=abc"))
    }

    @Test
    fun `비슷한 다른 경로는 우리 링크가 아니다`() {
        assertNull(Routes.placeIdFromDeepLink("https://kim2214.github.io/petmap/places?id=abc"))
        assertNull(Routes.placeIdFromDeepLink("https://kim2214.github.io/petmap/place/abc?id=abc"))
    }

    @Test
    fun `매니페스트의 App Link 경로는 파서가 받는 경로와 같다`() {
        // 단위 테스트의 작업 디렉터리는 모듈(app) 루트
        val manifest = java.io.File("src/main/AndroidManifest.xml").readText()
        val paths = Regex("""android:path="([^"]+)"""").findAll(manifest).map { it.groupValues[1] }.toSet()
        assertEquals(Routes.APP_LINK_PATHS, paths)
        assertEquals(false, manifest.contains("android:pathPrefix"))
    }

    @Test
    fun `구버전 petmap 스킴도 읽는다`() {
        assertEquals("행복카페_37.5_127.0", Routes.placeIdFromDeepLink("petmap://place/%ED%96%89%EB%B3%B5%EC%B9%B4%ED%8E%98_37.5_127.0"))
    }

    @Test
    fun `우리 링크가 아니거나 id 가 없으면 null`() {
        assertNull(Routes.placeIdFromDeepLink("https://kim2214.github.io/privacy-policy.html"))
        assertNull(Routes.placeIdFromDeepLink("https://example.com/petmap/place?id=x"))
        assertNull(Routes.placeIdFromDeepLink("https://kim2214.github.io/petmap/place"))
        assertNull(Routes.placeIdFromDeepLink("https://kim2214.github.io/petmap/place?id="))
        assertNull(Routes.placeIdFromDeepLink("petmap://other/x"))
        assertNull(Routes.placeIdFromDeepLink("not a url"))
    }
}
