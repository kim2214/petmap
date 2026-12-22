package com.kimdev.petmap.fake

import com.kimdev.petmap.domain.model.DataInfo
import com.kimdev.petmap.domain.model.FavoriteSnapshot
import com.kimdev.petmap.domain.model.GeoBounds
import com.kimdev.petmap.domain.model.GeoClusterCell
import com.kimdev.petmap.domain.model.PetFilter
import com.kimdev.petmap.domain.model.Place
import com.kimdev.petmap.domain.model.PlaceCategory
import com.kimdev.petmap.domain.model.Region
import com.kimdev.petmap.domain.model.RegionCount
import com.kimdev.petmap.domain.repository.PlaceRepository
import com.kimdev.petmap.domain.util.distanceMeters
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map

/**
 * 메모리 기반 PlaceRepository 페이크.
 * - [dataset] 을 단일 소스로 사용해 search/getPlacesInBounds 가 카테고리·질의로 필터링.
 * - 어떤 메서드가 어떤 인자로 호출됐는지 기록해 ViewModel 의 분기 로직을 검증한다.
 */
class FakePlaceRepository : PlaceRepository {

    var dataset: List<Place> = emptyList()
    private val favorites = MutableStateFlow<Set<String>>(emptySet())
    val memos = mutableMapOf<String, String?>()

    // 호출 기록
    var ensureSeededCount = 0
    var searchCount = 0
    var searchNearbyCount = 0
    var lastSearchNearbyOrigin: Pair<Double, Double>? = null
    var lastSearchLimit: Int? = null
    var lastSearchNearbyLimit: Int? = null
    var lastSearchNearbyRadiusKm: Double? = null
    var lastCategories: Set<PlaceCategory>? = null
    var lastPetFilters: Set<PetFilter>? = null
    var lastBoundsLimit: Int? = null
    var lastClusterCellsLimit: Int? = null

    fun setFavorites(ids: Set<String>) { favorites.value = ids }

    private val _dataVersion = MutableStateFlow(0L)
    override val dataVersion: StateFlow<Long> = _dataVersion

    /** 원격 갱신으로 데이터가 교체된 것처럼 세대를 올린다 (dataset 은 호출 측이 먼저 바꾼다) */
    fun simulateDataReplaced() { _dataVersion.value++ }

    private fun List<Place>.filterBy(
        query: String,
        categories: Set<PlaceCategory>,
        petFilters: Set<PetFilter> = emptySet(),
        myPetKg: Double? = null,
        region: Region? = null,
    ): List<Place> =
        filter { p ->
            (query.isBlank() || p.name.contains(query, ignoreCase = true)) &&
                (categories.isEmpty() || p.category in categories) &&
                petFilters.all { it.matches(p, myPetKg) } &&
                (region == null || p.roadAddress.startsWith(region.prefix))
        }

    /** 설정하면 ensureSeeded 가 이 예외를 던진다 (에셋 DB 준비 실패 시뮬레이션) */
    var seedFailure: Throwable? = null

    /** 설정하면 ensureSeeded 가 완료될 때까지 기다린다 (시딩 중 동작 검증) */
    var seedGate: CompletableDeferred<Unit>? = null
    var lastBoundsCenter: Pair<Double, Double>? = null

    override suspend fun ensureSeeded() {
        ensureSeededCount++
        seedGate?.await()
        seedFailure?.let { throw it }
    }

    override suspend fun getDataInfo(): DataInfo = DataInfo(dataDate = null, placeCount = dataset.size)

    /** 설정하면 즐겨찾기 쓰기(toggle/remove/restore/memo)가 이 예외를 던진다 (디스크 부족 등 시뮬레이션) */
    var favoriteWriteFailure: Throwable? = null

    override suspend fun updateFavoriteMemo(placeId: String, memo: String?) {
        favoriteWriteFailure?.let { throw it }
        memos[placeId] = memo?.trim()?.takeIf { it.isNotEmpty() }
    }

    override suspend fun getPlacesInBounds(
        centerLat: Double,
        centerLng: Double,
        radiusKm: Double,
        categories: Set<PlaceCategory>,
        petFilters: Set<PetFilter>,
        myPetKg: Double?,
        limit: Int,
    ): List<Place> {
        lastCategories = categories
        lastPetFilters = petFilters
        lastBoundsLimit = limit
        lastBoundsCenter = centerLat to centerLng
        return dataset.filterBy("", categories, petFilters, myPetKg).take(limit)
    }

    override suspend fun getClusterCells(
        centerLat: Double,
        centerLng: Double,
        radiusKm: Double,
        categories: Set<PlaceCategory>,
        petFilters: Set<PetFilter>,
        myPetKg: Double?,
        gridDivisions: Int,
        limit: Int,
    ): List<GeoClusterCell> {
        lastCategories = categories
        lastPetFilters = petFilters
        lastClusterCellsLimit = limit
        lastBoundsCenter = centerLat to centerLng
        // 소수 1자리 그리드로 묶어 셀별 개수 집계(테스트용 근사)
        return dataset.filterBy("", categories, petFilters, myPetKg)
            .groupBy { Math.round(it.lat * 10) / 10.0 to Math.round(it.lng * 10) / 10.0 }
            .map { (key, members) ->
                GeoClusterCell(
                    lat = key.first, lng = key.second, count = members.size,
                    minLat = key.first - 0.05, maxLat = key.first + 0.05,
                    minLng = key.second - 0.05, maxLng = key.second + 0.05,
                )
            }
            .take(limit)
    }

    override suspend fun getPlacesInCell(
        cell: GeoClusterCell,
        categories: Set<PlaceCategory>,
        petFilters: Set<PetFilter>,
        myPetKg: Double?,
        limit: Int,
    ): List<Place> {
        lastCategories = categories
        lastPetFilters = petFilters
        return dataset.filterBy("", categories, petFilters, myPetKg)
            .filter { it.lat in cell.minLat..cell.maxLat && it.lng in cell.minLng..cell.maxLng }
            .take(limit)
    }

    /** 설정하면 search 가 완료될 때까지 suspend 한다 (진행 중 취소 시나리오 재현용) */
    var searchGate: CompletableDeferred<Unit>? = null
    var lastSearchPetFilters: Set<PetFilter>? = null
    var lastSearchMyPetKg: Double? = null
    var lastSearchNearbyPetFilters: Set<PetFilter>? = null
    var lastSearchNearbyMyPetKg: Double? = null
    var lastRegion: Region? = null

    /** 설정하면 search 가 이 예외를 던진다 (조회 실패 시뮬레이션) */
    var searchFailure: Throwable? = null
    /** 검색이 걸리는 시간(ms)을 요청 개수(limit)별로 — 자동완성(8건)과 마커 검색의 완료 순서를 만들 때 쓴다 */
    var searchDelayMs: (limit: Int) -> Long = { 0 }

    override suspend fun search(
        query: String,
        categories: Set<PlaceCategory>,
        petFilters: Set<PetFilter>,
        myPetKg: Double?,
        region: Region?,
        limit: Int,
    ): List<Place> {
        searchCount++
        lastRegion = region
        lastSearchLimit = limit
        lastCategories = categories
        lastSearchPetFilters = petFilters
        lastSearchMyPetKg = myPetKg
        searchGate?.await()
        searchDelayMs(limit).let { if (it > 0) kotlinx.coroutines.delay(it) }
        searchFailure?.let { throw it }
        return dataset.filterBy(query, categories, petFilters, myPetKg, region).take(limit)
    }

    override suspend fun searchNearby(
        query: String,
        categories: Set<PlaceCategory>,
        userLat: Double,
        userLng: Double,
        radiusKm: Double?,
        petFilters: Set<PetFilter>,
        myPetKg: Double?,
        region: Region?,
        limit: Int,
    ): List<Place> {
        searchNearbyCount++
        lastSearchNearbyOrigin = userLat to userLng
        lastSearchNearbyPetFilters = petFilters
        lastSearchNearbyMyPetKg = myPetKg
        lastSearchNearbyLimit = limit
        lastSearchNearbyRadiusKm = radiusKm
        lastCategories = categories
        lastRegion = region
        // 실제 구현처럼 동반 조건은 limit 전에 건다
        return dataset.filterBy(query, categories, petFilters, myPetKg, region)
            .map { it.copy(distanceMeters = distanceMeters(userLat, userLng, it.lat, it.lng)) }
            .filter { radiusKm == null || (it.distanceMeters ?: 0.0) <= radiusKm * 1000 }
            .sortedBy { it.distanceMeters }
            .take(limit)
    }

    /** 옛 id → 지금 id (실제 구현의 SamePlaceMatcher 폴백 흉내) */
    val legacyAliases = mutableMapOf<String, String>()

    override suspend fun getPlace(id: String): Place? =
        dataset.find { it.id == id } ?: legacyAliases[id]?.let { now -> dataset.find { it.id == now } }

    override suspend fun getPlaces(ids: List<String>): List<Place> =
        ids.mapNotNull { id -> dataset.find { it.id == id } }

    var regionCountsCalls = 0

    /** 설정하면 getRegionCounts 가 이 예외를 던진다 */
    var regionCountsFailure: Throwable? = null

    override suspend fun getRegionBounds(region: Region): GeoBounds? {
        val inRegion = dataset.filter { it.roadAddress.startsWith(region.prefix) }
        if (inRegion.isEmpty()) return null
        return GeoBounds(
            minLat = inRegion.minOf { it.lat }, maxLat = inRegion.maxOf { it.lat },
            minLng = inRegion.minOf { it.lng }, maxLng = inRegion.maxOf { it.lng },
        )
    }

    /** 실제 구현과 같은 규칙: 도로명주소 첫/둘째 토큰, 둘째가 시/군/구가 아니면 null 로 합친다 */
    override suspend fun getRegionCounts(): List<RegionCount> {
        regionCountsCalls++
        regionCountsFailure?.let { throw it }
        return dataset
            .map { it.roadAddress.split(" ") }
            .filter { it.size >= 2 }
            .groupBy { it[0] to it[1].takeIf(Region::isSigunguToken) }
            .map { (key, group) -> RegionCount(key.first, key.second, group.size) }
    }

    override fun observeFavorites(): Flow<List<Place>> =
        favorites.map { ids -> dataset.filter { it.id in ids } }

    override fun observeFavoriteIds(): Flow<Set<String>> = favorites

    override suspend fun toggleFavorite(place: Place) {
        favoriteWriteFailure?.let { throw it }
        favorites.value = if (place.id in favorites.value) favorites.value - place.id
        else favorites.value + place.id
    }

    override suspend fun removeFavorite(placeId: String): FavoriteSnapshot? {
        favoriteWriteFailure?.let { throw it }
        if (placeId !in favorites.value) return null
        val place = dataset.find { it.id == placeId } ?: return null
        favorites.value = favorites.value - placeId
        return FavoriteSnapshot(place.copy(isFavorite = true, memo = memos.remove(placeId)), addedAt = 0L)
    }

    override suspend fun restoreFavorite(snapshot: FavoriteSnapshot) {
        favoriteWriteFailure?.let { throw it }
        favorites.value = favorites.value + snapshot.place.id
        memos[snapshot.place.id] = snapshot.place.memo
    }
}
