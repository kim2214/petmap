package com.kimdev.petmap.ui.list

import androidx.lifecycle.SavedStateHandle
import com.kimdev.petmap.core.location.UserLocation
import com.kimdev.petmap.domain.model.PetFilter
import com.kimdev.petmap.domain.model.Region
import com.kimdev.petmap.domain.model.PlaceCategory
import com.kimdev.petmap.fake.FakeLocationProvider
import com.kimdev.petmap.fake.FakePlaceRepository
import com.kimdev.petmap.fake.FakePetProfileStore
import com.kimdev.petmap.fake.FakeRecentSearchStore
import com.kimdev.petmap.fake.testPlace
import com.kimdev.petmap.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ListViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repo = FakePlaceRepository()

    private val petProfileStore = FakePetProfileStore()

    private val locationProvider = FakeLocationProvider()

    private fun viewModel(
        location: UserLocation? = null,
        savedState: SavedStateHandle = SavedStateHandle(),
    ): ListViewModel =
        ListViewModel(
            repo,
            locationProvider.apply { this.location = location },
            FakeRecentSearchStore(),
            petProfileStore,
            mainDispatcherRule.testDispatcher,
            savedState,
        )

    @Test
    fun `시딩 실패 시 seedFailed 로 드러내고 retry 가 준비부터 다시 한다`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = listOf(testPlace("a"))
        repo.seedFailure = IllegalStateException("asset copy failed")
        val vm = viewModel()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.seedFailed)
        assertFalse(vm.uiState.value.isLoading)

        repo.seedFailure = null
        vm.retry()
        advanceUntilIdle()

        assertEquals(2, repo.ensureSeededCount)
        assertFalse(vm.uiState.value.seedFailed)
        assertEquals(listOf("a"), vm.uiState.value.places.map { it.id })
    }

    @Test
    fun `hasLoaded 는 첫 조회 뒤 true 로 유지되고 retry 에서만 되돌아간다`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = listOf(testPlace("카페"))
        val vm = viewModel()
        assertFalse(vm.uiState.value.hasLoaded) // 첫 결과 전 → 스켈레톤
        advanceUntilIdle()
        assertTrue(vm.uiState.value.hasLoaded)

        // "결과 없음" 상태에서 글자를 더 쳐도 스켈레톤으로 되돌아가지 않는다
        vm.onQueryChange("없는이름")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.places.isEmpty())
        vm.onQueryChange("없는이름을")
        assertTrue(vm.uiState.value.hasLoaded)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.hasLoaded)

        vm.retry()
        assertFalse(vm.uiState.value.hasLoaded)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.hasLoaded)
    }

    @Test
    fun `초기화 시 시딩하고 위치 없으면 hasLocation false`() = runTest(mainDispatcherRule.testDispatcher) {
        val vm = viewModel(location = null)
        advanceUntilIdle()

        assertEquals(1, repo.ensureSeededCount)
        assertFalse(vm.uiState.value.hasLocation)
        assertFalse(vm.uiState.value.isLoading)
    }

    @Test
    fun `검색어와 필터가 저장되어 새 인스턴스에서 복원된다`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = listOf(testPlace("cafe", name = "행복카페", category = PlaceCategory.CAFE))
        val saved = SavedStateHandle()
        val vm = viewModel(savedState = saved)
        advanceUntilIdle()

        vm.onQueryChange("카페")
        vm.toggleCategory(PlaceCategory.CAFE)
        vm.setSortByDistance(true)
        vm.setOpenNowOnly(true)
        advanceUntilIdle()

        // 같은 SavedStateHandle 로 재생성(프로세스 사망 후 복원 시나리오).
        // 위치가 있어야 거리순이 유지된다 (위치를 못 얻으면 끄는 동작은 별도 테스트)
        val restored = viewModel(location = UserLocation(37.5, 127.0), savedState = saved)
        advanceUntilIdle()
        val s = restored.uiState.value
        assertEquals("카페", s.query)
        assertEquals(setOf(PlaceCategory.CAFE), s.selectedCategories)
        assertTrue(s.sortByDistance)
        assertTrue(s.openNowOnly)
    }

    @Test
    fun `위치 제공되면 hasLocation true`() = runTest(mainDispatcherRule.testDispatcher) {
        val vm = viewModel(location = UserLocation(37.5, 127.0))
        advanceUntilIdle()

        assertTrue(vm.uiState.value.hasLocation)
    }

    @Test
    fun `기본 검색은 search 를 limit 200 으로 호출`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = listOf(testPlace("a"), testPlace("b"))
        val vm = viewModel()
        advanceUntilIdle()

        assertTrue(repo.searchCount >= 1)
        assertEquals(0, repo.searchNearbyCount)
        assertEquals(200, repo.lastSearchLimit)
        assertEquals(2, vm.uiState.value.places.size)
    }

    @Test
    fun `거리순은 반경을 넘겨 주변만 남기고, 0건이면 화면이 거리순 해제를 안내할 수 있게 sortByDistance 를 유지`() =
        runTest(mainDispatcherRule.testDispatcher) {
            repo.dataset = listOf(
                testPlace("near", lat = 37.52, lng = 127.02),
                testPlace("far", lat = 35.10, lng = 129.00), // 부산 — 반경 밖
            )
            val vm = viewModel(location = UserLocation(37.5, 127.0))
            advanceUntilIdle()

            vm.setSortByDistance(true)
            advanceUntilIdle()

            assertEquals(ListViewModel.NEARBY_RADIUS_KM, repo.lastSearchNearbyRadiusKm)
            assertEquals(listOf("near"), vm.uiState.value.places.map { it.id })

            repo.dataset = listOf(testPlace("far", lat = 35.10, lng = 129.00))
            vm.retry()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.places.isEmpty())
            assertTrue(vm.uiState.value.sortByDistance)
        }

    @Test
    fun `원격 갱신으로 데이터가 바뀌면 현재 조건으로 다시 조회하고 불러 둔 지역 개수도 새로 받는다`() =
        runTest(mainDispatcherRule.testDispatcher) {
            repo.dataset = listOf(testPlace("old", roadAddress = "서울특별시 강남구 1"))
            val vm = viewModel()
            advanceUntilIdle()
            vm.loadRegionCounts(); advanceUntilIdle()
            assertEquals(listOf("서울특별시"), vm.uiState.value.regionCounts.map { it.sido })

            repo.dataset = listOf(testPlace("new", roadAddress = "부산광역시 해운대구 1"))
            repo.simulateDataReplaced()
            advanceUntilIdle()

            assertEquals(listOf("new"), vm.uiState.value.places.map { it.id })
            assertEquals(listOf("부산광역시"), vm.uiState.value.regionCounts.map { it.sido })
        }

    @Test
    fun `거리순 정렬이고 위치 있으면 searchNearby 사용`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = listOf(testPlace("a"))
        val vm = viewModel(location = UserLocation(37.5, 127.0))
        advanceUntilIdle()

        vm.setSortByDistance(true)
        advanceUntilIdle()

        assertTrue(repo.searchNearbyCount >= 1)
    }

    @Test
    fun `화면 복귀 시 멀리 이동했으면 새 위치로 다시 조회한다`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = listOf(testPlace("a"))
        val vm = viewModel(location = UserLocation(37.5, 127.0)) // 서울
        advanceUntilIdle()
        vm.setSortByDistance(true)
        advanceUntilIdle()
        assertEquals(37.5 to 127.0, repo.lastSearchNearbyOrigin)

        // 제자리(약 50m)에서는 다시 조회하지 않는다 — 위치 오차로 목록이 흔들리면 안 된다
        val before = repo.searchNearbyCount
        locationProvider.location = UserLocation(37.5004, 127.0)
        vm.refreshLocation()
        advanceUntilIdle()
        assertEquals(before, repo.searchNearbyCount)

        // 앱을 켜 둔 채 부산으로 이동 → 부산 기준으로 다시 조회
        locationProvider.location = UserLocation(35.18, 129.07)
        vm.refreshLocation()
        advanceUntilIdle()
        assertEquals(35.18 to 129.07, repo.lastSearchNearbyOrigin)
    }

    @Test
    fun `화면 복귀 시 위치를 새로 얻으면 거리가 채워진다`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = listOf(testPlace("a"))
        val vm = viewModel(location = null) // 권한 없이 시작
        advanceUntilIdle()
        assertFalse(vm.uiState.value.hasLocation)

        locationProvider.location = UserLocation(37.5, 127.0) // 시스템 설정에서 권한을 켜고 돌아옴
        vm.refreshLocation()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.hasLocation)
    }

    @Test
    fun `거리순 정렬이어도 위치 없으면 search 로 폴백`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = listOf(testPlace("a"))
        val vm = viewModel(location = null)
        advanceUntilIdle()

        vm.setSortByDistance(true)
        advanceUntilIdle()

        assertEquals(0, repo.searchNearbyCount)
        assertTrue(repo.searchCount >= 1)
    }

    @Test
    fun `복원된 거리순인데 위치를 못 얻으면 거리순을 끄고 알린다`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = listOf(testPlace("a"))
        val saved = SavedStateHandle(mapOf("list_sort_by_distance" to true))
        val vm = viewModel(location = null, savedState = saved)
        val received = mutableListOf<ListEvent>()
        val job = launch { vm.events.toList(received) }
        advanceUntilIdle()

        assertFalse(vm.uiState.value.sortByDistance)
        assertEquals(listOf<ListEvent>(ListEvent.LocationUnavailable), received)
        assertEquals(listOf("a"), vm.uiState.value.places.map { it.id })
        job.cancel()
    }

    @Test
    fun `첫 조회와 칩 탭은 디바운스 없이 바로, 타이핑만 기다린다`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = listOf(testPlace("카페", category = PlaceCategory.CAFE))
        val vm = viewModel()
        runCurrent()
        assertEquals(1, repo.searchCount) // 첫 조회 즉시

        vm.toggleCategory(PlaceCategory.CAFE)
        runCurrent()
        assertEquals(2, repo.searchCount) // 칩 탭 즉시

        vm.onQueryChange("카")
        runCurrent()
        assertEquals(2, repo.searchCount) // 타이핑은 대기
        advanceTimeBy(300)
        assertEquals(3, repo.searchCount)
    }

    @Test
    fun `영업중 필터는 limit 400 으로 가져오고 영업중만 남긴다`() = runTest(mainDispatcherRule.testDispatcher) {
        // "24시간"=항상 영업, 시간정보 없음=판단불가(null)→제외
        repo.dataset = listOf(
            testPlace("open", operatingTime = "24시간"),
            testPlace("unknown", operatingTime = null),
        )
        val vm = viewModel()
        advanceUntilIdle()

        vm.setOpenNowOnly(true)
        advanceUntilIdle()

        assertEquals(400, repo.lastSearchLimit)
        assertEquals(listOf("open"), vm.uiState.value.places.map { it.id })
    }

    @Test
    fun `영업중이 한 페이지를 넘으면 조회가 한도 미만이어도 다음 페이지를 불러올 수 있다`() =
        runTest(mainDispatcherRule.testDispatcher) {
            // 300곳(조회 한도 400 미만) 중 250곳이 영업중: 200곳만 보이고 끝나면 50곳을 볼 길이 없다
            repo.dataset = (1..250).map { testPlace("o$it", operatingTime = "24시간") } + (1..50).map { testPlace("c$it") }
            val vm = viewModel()
            advanceUntilIdle()

            vm.setOpenNowOnly(true)
            advanceUntilIdle()
            assertEquals(200, vm.uiState.value.places.size)
            assertTrue(vm.uiState.value.canLoadMore)

            vm.loadMore()
            advanceUntilIdle()
            assertEquals(250, vm.uiState.value.places.size)
            assertFalse(vm.uiState.value.canLoadMore)
        }

    @Test
    fun `이름순 첫 진입에서도 위치를 알면 카드에 거리가 채워진다 - 위치가 조회보다 늦어도`() =
        runTest(mainDispatcherRule.testDispatcher) {
            repo.dataset = listOf(testPlace("a", lat = 37.51, lng = 127.0))
            locationProvider.delayMs = 1_000 // 첫 조회가 끝난 뒤에야 위치가 들어온다
            val vm = viewModel(location = UserLocation(37.5, 127.0))
            advanceTimeBy(500)
            assertEquals(listOf("a"), vm.uiState.value.places.map { it.id })

            advanceUntilIdle()
            val distance = vm.uiState.value.places.single().distanceMeters
            assertTrue("≈ 1.1km 이어야 함: $distance", distance != null && distance in 1000.0..1300.0)
            assertEquals(1, repo.searchCount) // 다시 조회하지 않고 거리만 채웠다
        }

    @Test
    fun `이름순 첫 진입에서 위치를 바로 알면 첫 결과부터 거리가 있다`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = listOf(testPlace("a", lat = 37.51, lng = 127.0))
        val vm = viewModel(location = UserLocation(37.5, 127.0))
        advanceUntilIdle()

        assertTrue(vm.uiState.value.places.single().distanceMeters != null)
    }

    @Test
    fun `지역을 고르면 그 지역만 조회되고 SavedStateHandle 에 보존된다`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = listOf(
            testPlace("goyang", roadAddress = "경기도 고양시 덕양구 동세로 19"),
            testPlace("suwon", roadAddress = "경기도 수원시 팔달구 1"),
            testPlace("seoul", roadAddress = "서울특별시 강남구 2"),
        )
        val savedState = SavedStateHandle()
        val vm = viewModel(savedState = savedState)
        advanceUntilIdle()
        assertEquals(3, vm.uiState.value.places.size)

        vm.setRegion(Region("경기도", "고양시"))
        advanceUntilIdle()
        assertEquals(listOf("goyang"), vm.uiState.value.places.map { it.id })
        assertEquals(Region("경기도", "고양시"), repo.lastRegion)

        vm.setRegion(Region("경기도"))
        advanceUntilIdle()
        assertEquals(setOf("goyang", "suwon"), vm.uiState.value.places.map { it.id }.toSet())

        // 프로세스 사망 후 복원
        val restored = viewModel(savedState = savedState)
        advanceUntilIdle()
        assertEquals(Region("경기도"), restored.uiState.value.region)

        // 개수는 한 번만 조회한다
        vm.loadRegionCounts(); advanceUntilIdle()
        vm.loadRegionCounts(); advanceUntilIdle()
        assertEquals(1, repo.regionCountsCalls)
        assertEquals(2, vm.uiState.value.regionCounts.count { it.sido == "경기도" })
    }

    @Test
    fun `내 아이 필터는 등록 체중으로 거르고 체중 등록 해제 시 자동으로 꺼진다`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = listOf(
            testPlace("all", maxPetKg = 999.0),
            testPlace("small", maxPetKg = 9.99),
            testPlace("unknown"),
        )
        val vm = viewModel()
        advanceUntilIdle()

        vm.setMyPetWeight(12.0) // 칩에서 등록 → 저장 + 필터 on
        advanceUntilIdle()
        assertEquals(12.0, petProfileStore.weightKg.value)
        assertEquals(setOf(PetFilter.MY_PET), vm.uiState.value.petFilters)
        assertEquals(listOf("all"), vm.uiState.value.places.map { it.id })

        petProfileStore.setWeight(5.0) // 설정 화면에서 변경 → 재조회
        advanceUntilIdle()
        assertEquals(listOf("all", "small"), vm.uiState.value.places.map { it.id })

        petProfileStore.setWeight(null) // 등록 해제 → 칩도 꺼지고 전체
        advanceUntilIdle()
        assertTrue(PetFilter.MY_PET !in vm.uiState.value.petFilters)
        assertEquals(3, vm.uiState.value.places.size)
    }

    @Test
    fun `동반 조건 필터는 AND 로 거르고 정보 없는 장소는 제외한다`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = listOf(
            testPlace("both", allowedPetSize = "모두 가능", indoorAllowed = true),
            testPlace("indoorOnly", allowedPetSize = "소형", indoorAllowed = true),
            testPlace("noInfo"), // 크기·실내 정보 없음
        )
        val vm = viewModel()
        advanceUntilIdle()

        vm.togglePetFilter(PetFilter.INDOOR)
        advanceUntilIdle()
        assertEquals(200, repo.lastSearchLimit) // SQL 에서 거르므로 넉넉히 가져올 필요 없다
        assertEquals(setOf(PetFilter.INDOOR), repo.lastSearchPetFilters)
        assertEquals(listOf("both", "indoorOnly"), vm.uiState.value.places.map { it.id })

        vm.togglePetFilter(PetFilter.ANY_SIZE) // 실내 AND 모든 크기
        advanceUntilIdle()
        assertEquals(listOf("both"), vm.uiState.value.places.map { it.id })
    }

    @Test
    fun `동반 조건은 저장소에 넘겨 limit 전에 걸린다 - 희소 조건이 상한 밖으로 밀려 유실되지 않는다`() =
        runTest(mainDispatcherRule.testDispatcher) {
            // 이름순 앞 450곳은 정보 없음, 맨 뒤 한 곳만 실외 가능 — 잘라낸 뒤 거르면 0건이 된다
            repo.dataset = List(450) { testPlace("p%03d".format(it)) } +
                testPlace("z-outdoor", outdoorAllowed = true, maxPetKg = 30.0)
            petProfileStore.setWeight(20.0)
            val vm = viewModel()
            advanceUntilIdle()

            vm.togglePetFilter(PetFilter.OUTDOOR)
            vm.togglePetFilter(PetFilter.MY_PET)
            advanceUntilIdle()

            assertEquals(setOf(PetFilter.OUTDOOR, PetFilter.MY_PET), repo.lastSearchPetFilters)
            assertEquals(20.0, repo.lastSearchMyPetKg)
            assertEquals(listOf("z-outdoor"), vm.uiState.value.places.map { it.id })
        }

    @Test
    fun `거리순에서도 동반 조건과 체중을 searchNearby 에 넘긴다`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = listOf(
            testPlace("ok", indoorAllowed = true),
            testPlace("noInfo"),
        )
        val vm = viewModel(location = UserLocation(37.5, 127.0))
        advanceUntilIdle()

        vm.setSortByDistance(true)
        vm.togglePetFilter(PetFilter.INDOOR)
        advanceUntilIdle()

        assertEquals(setOf(PetFilter.INDOOR), repo.lastSearchNearbyPetFilters)
        assertEquals(listOf("ok"), vm.uiState.value.places.map { it.id })
    }

    @Test
    fun `지역 개수 조회 실패는 regionCountsError 로 드러나고 다시 부르면 복구된다`() =
        runTest(mainDispatcherRule.testDispatcher) {
            repo.dataset = listOf(testPlace("goyang", roadAddress = "경기도 고양시 덕양구 동세로 19"))
            repo.regionCountsFailure = IllegalStateException("db closed")
            val vm = viewModel()
            advanceUntilIdle()

            vm.loadRegionCounts(); advanceUntilIdle()
            assertTrue(vm.uiState.value.regionCountsError)
            assertTrue(vm.uiState.value.regionCounts.isEmpty())

            repo.regionCountsFailure = null
            vm.loadRegionCounts(); advanceUntilIdle()
            assertFalse(vm.uiState.value.regionCountsError)
            assertEquals(1, vm.uiState.value.regionCounts.size)
        }

    @Test
    fun `동반 조건 필터가 저장되어 새 인스턴스에서 복원된다`() = runTest(mainDispatcherRule.testDispatcher) {
        val saved = SavedStateHandle()
        val vm = viewModel(savedState = saved)
        advanceUntilIdle()
        vm.togglePetFilter(PetFilter.OUTDOOR)
        advanceUntilIdle()

        val restored = viewModel(savedState = saved)
        advanceUntilIdle()
        assertEquals(setOf(PetFilter.OUTDOOR), restored.uiState.value.petFilters)
    }

    @Test
    fun `clearFilters 는 카테고리와 동반 조건을 함께 되돌린다`() = runTest(mainDispatcherRule.testDispatcher) {
        val vm = viewModel()
        advanceUntilIdle()
        vm.toggleCategory(PlaceCategory.CAFE)
        vm.togglePetFilter(PetFilter.INDOOR)
        advanceUntilIdle()

        vm.clearFilters()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.selectedCategories.isEmpty())
        assertTrue(vm.uiState.value.petFilters.isEmpty())
    }

    @Test
    fun `카테고리 토글이 선택 상태와 재검색에 반영된다`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = listOf(
            testPlace("cafe", category = PlaceCategory.CAFE),
            testPlace("hosp", category = PlaceCategory.HOSPITAL),
        )
        val vm = viewModel()
        advanceUntilIdle()

        vm.toggleCategory(PlaceCategory.CAFE)
        advanceUntilIdle()

        assertEquals(setOf(PlaceCategory.CAFE), vm.uiState.value.selectedCategories)
        assertEquals(setOf(PlaceCategory.CAFE), repo.lastCategories)
        assertEquals(listOf("cafe"), vm.uiState.value.places.map { it.id })

        // 다시 토글하면 해제
        vm.toggleCategory(PlaceCategory.CAFE)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.selectedCategories.isEmpty())
    }

    @Test
    fun `결과는 200개로 잘린다`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = (1..250).map { testPlace("p$it") }
        val vm = viewModel()
        advanceUntilIdle()

        assertEquals(200, vm.uiState.value.places.size)
    }

    @Test
    fun `즐겨찾기 토글이 목록의 isFavorite 에 반영된다`() = runTest(mainDispatcherRule.testDispatcher) {
        val place = testPlace("a")
        repo.dataset = listOf(place)
        val vm = viewModel()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.places.first().isFavorite)

        vm.toggleFavorite(place)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.places.first().isFavorite)
    }

    @Test
    fun `첫 페이지는 200건이고 더 있으면 canLoadMore true`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = (1..250).map { testPlace("p$it") }
        val vm = viewModel()
        advanceUntilIdle()

        assertEquals(200, repo.lastSearchLimit)
        assertEquals(200, vm.uiState.value.places.size)
        assertTrue(vm.uiState.value.canLoadMore)
        assertFalse(vm.uiState.value.reachedLimit)
    }

    @Test
    fun `결과가 페이지보다 적으면 canLoadMore false`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = (1..20).map { testPlace("p$it") }
        val vm = viewModel()
        advanceUntilIdle()

        assertEquals(20, vm.uiState.value.places.size)
        assertFalse(vm.uiState.value.canLoadMore)
    }

    @Test
    fun `loadMore 는 다음 페이지를 이어 붙인다`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = (1..450).map { testPlace("p$it") }
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(200, vm.uiState.value.places.size)

        vm.loadMore()
        advanceUntilIdle()
        assertEquals(400, repo.lastSearchLimit)
        assertEquals(400, vm.uiState.value.places.size)
        assertTrue(vm.uiState.value.canLoadMore)
        assertFalse(vm.uiState.value.isLoadingMore)
    }

    @Test
    fun `영업중 결과가 희소하면 화면 요청 없이 페이지가 찰 때까지(또는 끝까지) 이어서 불러온다`() =
        runTest(mainDispatcherRule.testDispatcher) {
            // 450곳 중 영업중은 1곳: 400건을 가져와도 목록은 1건 그대로라 화면은 다음 로드를 요청하지 않는다
            repo.dataset = listOf(testPlace("open", operatingTime = "24시간")) + (1..449).map { testPlace("p$it") }
            val vm = viewModel()
            advanceUntilIdle()

            vm.setOpenNowOnly(true)
            advanceUntilIdle()

            assertEquals(listOf("open"), vm.uiState.value.places.map { it.id })
            assertEquals(800, repo.lastSearchLimit) // 400 → 800 으로 이어서 조회해 끝까지 봤다
            assertFalse(vm.uiState.value.canLoadMore)
            assertFalse(vm.uiState.value.isLoadingMore)
        }

    @Test
    fun `즐겨찾기 쓰기가 실패하면 크래시 대신 FavoriteWriteFailed 이벤트를 보낸다`() =
        runTest(mainDispatcherRule.testDispatcher) {
            repo.dataset = listOf(testPlace("a"))
            val vm = viewModel()
            advanceUntilIdle()
            val received = mutableListOf<ListEvent>()
            val job = launch { vm.events.toList(received) }

            repo.favoriteWriteFailure = IllegalStateException("database or disk is full")
            vm.toggleFavorite(testPlace("a"))
            advanceUntilIdle()

            assertEquals(listOf<ListEvent>(ListEvent.FavoriteWriteFailed), received)
            assertFalse(vm.uiState.value.places.single().isFavorite)
            job.cancel()
        }

    @Test
    fun `추가 로드가 실패하면 목록은 두고 loadMoreFailed 로 알리며 다시 시도하면 같은 페이지를 요청한다`() =
        runTest(mainDispatcherRule.testDispatcher) {
            repo.dataset = (1..450).map { testPlace("p$it") }
            val vm = viewModel()
            advanceUntilIdle()

            repo.searchFailure = IllegalStateException("db busy")
            vm.loadMore()
            advanceUntilIdle()
            assertEquals(200, vm.uiState.value.places.size)
            assertTrue(vm.uiState.value.loadMoreFailed)
            assertFalse(vm.uiState.value.isError)
            assertFalse(vm.uiState.value.isLoadingMore)

            repo.searchFailure = null
            vm.loadMore()
            advanceUntilIdle()
            assertEquals(400, repo.lastSearchLimit)
            assertEquals(400, vm.uiState.value.places.size)
            assertFalse(vm.uiState.value.loadMoreFailed)
        }

    @Test
    fun `검색 조건이 바뀌면 페이지가 첫 페이지로 초기화된다`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = (1..450).map { testPlace("p$it", name = "카페$it") }
        val vm = viewModel()
        advanceUntilIdle()
        vm.loadMore()
        advanceUntilIdle()
        assertEquals(400, repo.lastSearchLimit)

        vm.onQueryChange("카페")
        advanceUntilIdle()
        assertEquals(200, repo.lastSearchLimit)
        assertEquals(200, vm.uiState.value.places.size)
    }

    @Test
    fun `상한에 닿으면 canLoadMore 대신 reachedLimit 을 알린다`() = runTest(mainDispatcherRule.testDispatcher) {
        // 상한(2000)을 넘는 데이터: 10회 loadMore 후에는 더 불러오지 않고 안내로 전환
        repo.dataset = (1..2500).map { testPlace("p$it") }
        val vm = viewModel()
        advanceUntilIdle()
        repeat(20) {
            vm.loadMore()
            advanceUntilIdle()
        }

        assertEquals(2000, repo.lastSearchLimit)
        assertEquals(2000, vm.uiState.value.places.size)
        assertFalse(vm.uiState.value.canLoadMore)
        assertTrue(vm.uiState.value.reachedLimit)
    }

    // --- '영업 중' 결과의 시간 경과 갱신 ---

    @Test
    fun `영업중을 켜 둔 채 오래 있다 돌아오면 지금 기준으로 다시 거른다`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = listOf(testPlace("evening", operatingTime = "24시간"), testPlace("morning", operatingTime = null))
        val vm = viewModel()
        var now = 1_000_000L
        vm.clockMs = { now }
        advanceUntilIdle()
        vm.setOpenNowOnly(true)
        advanceUntilIdle()
        assertEquals(listOf("evening"), vm.uiState.value.places.map { it.id })
        val searches = repo.searchCount

        // 금방 돌아오면(탭 전환 등) 다시 조회하지 않는다
        now += ListViewModel.OPEN_NOW_REFRESH_MS - 1
        vm.refreshOpenNowIfStale()
        advanceUntilIdle()
        assertEquals(searches, repo.searchCount)

        // 그사이 한 곳은 문을 닫고 다른 곳이 열었다(시각이 흐른 것을 데이터로 흉내 낸다)
        repo.dataset = listOf(testPlace("evening", operatingTime = null), testPlace("morning", operatingTime = "24시간"))
        now += 1
        vm.refreshOpenNowIfStale()
        advanceUntilIdle()
        assertEquals(listOf("morning"), vm.uiState.value.places.map { it.id })

        // 방금 걸렀으니 곧바로 또 조회하지 않는다
        val after = repo.searchCount
        vm.refreshOpenNowIfStale()
        advanceUntilIdle()
        assertEquals(after, repo.searchCount)
    }

    @Test
    fun `영업중이 꺼져 있으면 오래 지나도 다시 조회하지 않는다`() = runTest(mainDispatcherRule.testDispatcher) {
        repo.dataset = listOf(testPlace("a", operatingTime = "24시간"))
        val vm = viewModel()
        var now = 1_000_000L
        vm.clockMs = { now }
        advanceUntilIdle()
        val searches = repo.searchCount

        now += 24 * 60 * 60_000L
        vm.refreshOpenNowIfStale()
        advanceUntilIdle()

        assertEquals(searches, repo.searchCount)
    }
}
