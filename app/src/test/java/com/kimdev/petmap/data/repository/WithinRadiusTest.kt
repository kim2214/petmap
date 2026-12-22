package com.kimdev.petmap.data.repository

import com.kimdev.petmap.fake.testPlace
import org.junit.Assert.assertEquals
import org.junit.Test

class WithinRadiusTest {

    private fun at(id: String, meters: Double) = testPlace(id).copy(distanceMeters = meters)

    @Test
    fun `반경 밖은 잘라낸다 - 박스 모서리의 42km 는 30km 주변이 아니다`() {
        val places = listOf(at("a", 100.0), at("b", 30_000.0), at("c", 30_001.0), at("d", 42_000.0))

        assertEquals(listOf("a", "b"), places.withinRadius(30.0).map { it.id })
    }

    @Test
    fun `반경이 없으면 그대로 둔다`() {
        val places = listOf(at("a", 100.0), at("d", 420_000.0))

        assertEquals(places, places.withinRadius(null))
    }
}
