package com.kimdev.petmap.ui.list

import kotlin.math.abs
import androidx.annotation.VisibleForTesting
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kimdev.petmap.core.common.DefaultDispatcher
import com.kimdev.petmap.core.location.LocationProvider
import com.kimdev.petmap.core.location.UserLocation
import com.kimdev.petmap.data.local.PetProfileStore
import com.kimdev.petmap.data.local.RecentSearchStore
import com.kimdev.petmap.data.repository.withFavorites
import com.kimdev.petmap.domain.model.PetFilter
import com.kimdev.petmap.domain.model.Place
import com.kimdev.petmap.domain.model.PlaceCategory
import com.kimdev.petmap.domain.model.Region
import com.kimdev.petmap.domain.model.RegionCount
import com.kimdev.petmap.domain.repository.PlaceRepository
import com.kimdev.petmap.domain.util.OpeningHours
import com.kimdev.petmap.domain.util.distanceMeters
import com.kimdev.petmap.core.location.LOCATION_REFRESH_METERS
import com.kimdev.petmap.ui.common.SavedFilters
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import javax.inject.Inject

data class ListUiState(
    val isLoading: Boolean = true,
    /** 첫 조회가 끝났는가(성공/실패 무관). false 인 동안만 스켈레톤을 보인다 */
    val hasLoaded: Boolean = false,
    val places: List<Place> = emptyList(),
    val query: String = "",
    val selectedCategories: Set<PlaceCategory> = emptySet(),
    val sortByDistance: Boolean = false,
    val openNowOnly: Boolean = false,
    /** 반려동물 동반 조건 (모든 크기/실내/실외/내 아이). 여러 개면 AND */
    val petFilters: Set<PetFilter> = emptySet(),
    /** 설정에 등록한 내 반려견 체중(kg). null 이면 '내 아이 가능' 칩이 등록 다이얼로그를 먼저 띄운다 */
    val myPetKg: Double? = null,
    /** 지역 브라우징: 시/도(·시/군/구). null 이면 전국 */
    val region: Region? = null,
    /** 지역 선택 시트용 개수. 시트를 처음 열 때 채워진다(비어 있으면 로딩 중) */
    val regionCounts: List<RegionCount> = emptyList(),
    /** 지역 개수 조회 실패 — 시트가 무한 로딩 대신 재시도를 보인다 */
    val regionCountsError: Boolean = false,
    val hasLocation: Boolean = false,
    val recentSearches: List<String> = emptyList(),
    /** 조회 실패 여부. true 면 "결과 없음"이 아니라 에러 상태로 표시한다. */
    val isError: Boolean = false,
    /** 에셋 DB 준비(복사/open) 실패 — 조회 실패(isError)와 구분해 원인 안내 */
    val seedFailed: Boolean = false,
    /** 다음 페이지가 있을 수 있음 → 목록 끝에서 추가 로드 */
    val canLoadMore: Boolean = false,
    /** 추가 페이지 로딩 중(첫 로딩 스피너와 구분) */
    val isLoadingMore: Boolean = false,
    /** 추가 페이지 조회 실패 — 이미 보이는 목록은 두고 끝에 "다시 시도"를 붙인다 */
    val loadMoreFailed: Boolean = false,
    /** 상한까지 불러왔다 → 더 보려면 검색어·필터로 좁혀야 한다는 안내 */
    val reachedLimit: Boolean = false,
)

/**
 * 목록 화면의 일회성 이벤트. 상태에 담고 consume 하면 `LaunchedEffect(key)` 가 취소되어
 * 스낵바가 표시 도중 사라진다(실제로 발생했던 버그) → 이벤트로 분리한다.
 */
sealed interface ListEvent {
    /** 권한은 있지만 위치를 얻지 못함(위치 서비스 꺼짐 등) */
    data object LocationUnavailable : ListEvent
    /** 즐겨찾기 쓰기 실패(저장 공간 부족·DB I/O 오류) — 하트는 그대로, 스낵바로만 알린다 */
    data object FavoriteWriteFailed : ListEvent
}

private data class SearchKey(
    val query: String,
    val categories: Set<PlaceCategory>,
    val sortByDistance: Boolean,
    val openNowOnly: Boolean,
    val petFilters: Set<PetFilter>,
    val myPetKg: Double?,
    val region: Region?,
)

@OptIn(FlowPreview::class)
@HiltViewModel
class ListViewModel @Inject constructor(
    private val repository: PlaceRepository,
    private val locationProvider: LocationProvider,
    private val recentSearchStore: RecentSearchStore,
    private val petProfileStore: PetProfileStore,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {

    // 프로세스 사망 후에도 검색어·필터·정렬을 복원한다.
    private val _uiState = MutableStateFlow(
        ListUiState(
            query = savedStateHandle[KEY_QUERY] ?: "",
            selectedCategories = SavedFilters.namesToCategories(savedStateHandle[KEY_CATEGORIES]),
            sortByDistance = savedStateHandle[KEY_SORT_BY_DISTANCE] ?: false,
            openNowOnly = savedStateHandle[KEY_OPEN_NOW_ONLY] ?: false,
            petFilters = SavedFilters.namesToPetFilters(savedStateHandle[KEY_PET_FILTERS]),
            myPetKg = petProfileStore.weightKg.value,
            region = savedStateHandle.get<String>(KEY_REGION_SIDO)?.let { Region(it, savedStateHandle[KEY_REGION_SIGUNGU]) },
        )
    )
    val uiState: StateFlow<ListUiState> = _uiState.asStateFlow()

    private val _events = Channel<ListEvent>(Channel.BUFFERED)
    val events: Flow<ListEvent> = _events.receiveAsFlow()

    private var favoriteIds: Set<String> = emptySet()
    private var userLocation: UserLocation? = null
    // 현재까지 불러온 페이지 크기. 검색 조건이 바뀌면 첫 페이지로 되돌린다.
    private var pageLimit = PAGE_SIZE
    // 진행 중인 조회(첫 페이지·추가 페이지·재조회 공용). 새 조회는 이전 것을 취소한다 — 그대로 두면
    // 늦게 끝난 옛 조회가 최신 결과를 덮어쓴다.
    private var searchJob: Job? = null
    // ensureSeeded 성공 여부. 실패 후 retry() 는 검색만 아니라 준비도 다시 한다.
    private var seeded = false

    /** 시작 시 위치 확보([seedAndLocate])가 끝났는지 — 그 전의 [refreshLocation] 은 같은 조회를 겹쳐 돌릴 뿐이다 */
    private var initialLocateDone = false

    /** 지금 시각(ms). 테스트가 시간을 흘려보낼 수 있게 바꿔 끼운다 */
    @VisibleForTesting
    internal var clockMs: () -> Long = System::currentTimeMillis

    /** '영업 중' 필터로 첫 페이지를 마지막으로 거른 시각 ([refreshOpenNowIfStale]) */
    private var openNowFilteredAtMs = 0L

    init {
        seedAndLocate()
        // 검색어/카테고리/정렬/필터 변경을 디바운스하여 재조회 + 상태 저장.
        // 디바운스는 타이핑에만 건다 — 첫 조회와 칩·정렬 탭까지 250ms 기다리면 매번 반 박자 늦게 반응한다.
        viewModelScope.launch {
            var lastQuery: String? = null
            _uiState
                .map { it.searchKey() }
                .distinctUntilChanged()
                .onEach { persist(it) }
                .debounce { key ->
                    val typing = lastQuery != null && key.query != lastQuery
                    lastQuery = key.query
                    if (typing) SEARCH_DEBOUNCE_MS else 0L
                }
                .collect { key ->
                    // 조건이 바뀌면 페이지를 처음부터 다시 센다
                    pageLimit = PAGE_SIZE
                    launchSearch(key)
                }
        }
        viewModelScope.launch {
            repository.observeFavoriteIds().collect { ids ->
                favoriteIds = ids
                _uiState.update { it.copy(places = it.places.withFavorites(ids)) }
            }
        }
        viewModelScope.launch {
            recentSearchStore.recent.collect { list ->
                _uiState.update { it.copy(recentSearches = list) }
            }
        }
        // 원격 갱신으로 데이터가 바뀌면 현재 조건으로 다시 조회하고, 불러 둔 지역 개수도 새로 받는다
        viewModelScope.launch {
            repository.dataVersion.drop(1).collect {
                if (!seeded) return@collect
                refreshSearch()
                reloadRegionCounts()
            }
        }
        // 체중은 SearchKey 에 포함돼 바뀌면 재조회된다. 등록 해제되면 '내 아이' 칩도 함께 꺼진다.
        viewModelScope.launch {
            petProfileStore.weightKg.collect { kg ->
                _uiState.update {
                    it.copy(myPetKg = kg, petFilters = if (kg == null) it.petFilters - PetFilter.MY_PET else it.petFilters)
                }
            }
        }
    }

    private suspend fun runSearch(key: SearchKey, loadingMore: Boolean = false) {
        _uiState.update {
            if (loadingMore) it.copy(isLoadingMore = true, loadMoreFailed = false)
            else it.copy(isLoading = true, isError = false, loadMoreFailed = false)
        }
        val loc = userLocation
        // 영업중 필터는 조회 후 걸러지므로, 걸러진 뒤에도 페이지가 채워지도록 더 넉넉히 가져온다.
        // 동반 조건은 SQL 에서 LIMIT 전에 걸린다 — 잘라낸 뒤 거르면 조건에 맞는 장소가 상한 밖으로 밀려 유실된다.
        val fetchLimit = if (key.openNowOnly) pageLimit * 2 else pageLimit

        runCatching {
            val fetched = if (key.sortByDistance && loc != null) {
                // 거리순은 "주변" 탐색 의도 → 반경 밖은 제외 (0건이면 화면이 거리순 해제를 안내)
                repository.searchNearby(
                    key.query, key.categories, loc.lat, loc.lng, NEARBY_RADIUS_KM,
                    petFilters = key.petFilters, myPetKg = key.myPetKg, region = key.region, limit = fetchLimit,
                )
            } else {
                repository.search(
                    key.query, key.categories, petFilters = key.petFilters, myPetKg = key.myPetKg,
                    region = key.region, limit = fetchLimit,
                )
            }
            val visible = if (key.openNowOnly) {
                val now = LocalDateTime.now()
                if (!loadingMore) openNowFilteredAtMs = clockMs()
                // 운영시간 파싱(정규식)은 CPU 작업이라 백그라운드에서 처리
                withContext(defaultDispatcher) {
                    fetched.filter { OpeningHours.isOpenNow(it.operatingTime, it.closedDays, now) == true }
                }
            } else {
                fetched
            }
            // 한도를 꽉 채워 돌아왔다면 DB 에 더 남아 있을 수 있다(필터 후 개수가 아니라 조회 개수로 판단).
            // 영업중은 두 배로 가져오므로, 조회는 한도 미만이어도 걸러진 결과가 한 페이지를 넘을 수 있다 —
            // 그 넘친 분량도 "더 있음"이다(빼먹으면 잘려 나간 장소를 끝까지 스크롤해도 볼 수 없다).
            // 위치를 알면 거리순을 켜지 않아도 카드에 거리를 표시한다. 첫 조회는 위치보다 먼저 시작하므로
            // 시작할 때 잡은 loc 이 아니라 지금의 위치를 다시 읽는다.
            FetchResult(
                visible.take(pageLimit).withDistancesFrom(userLocation),
                hasMore = fetched.size >= fetchLimit || visible.size > pageLimit,
            )
        }.onSuccess { result ->
            val canLoadMore = result.hasMore && pageLimit < MAX_LIMIT
            _uiState.update {
                it.copy(
                    isLoading = false,
                    hasLoaded = true,
                    isLoadingMore = false,
                    places = result.places.withFavorites(favoriteIds),
                    canLoadMore = canLoadMore,
                    reachedLimit = result.hasMore && pageLimit >= MAX_LIMIT,
                )
            }
            // 영업중 필터는 조회 후 걸러지므로 한 페이지가 덜 찰 수 있다. 화면은 "목록 개수가 바뀌어야"
            // 다음 페이지를 요청하기 때문에, 더 가져와도 영업중 장소가 그대로면 거기서 멈춰 뒤쪽 장소가
            // 조용히 숨는다 → 페이지가 찰 때까지(또는 상한까지) 여기서 이어서 불러온다.
            if (key.openNowOnly && canLoadMore && result.places.size < pageLimit) loadMore()
        }.onFailure { e ->
            // 취소(조건 변경으로 이전 조회가 밀려남)는 실패가 아니다 — 삼키면 교체된 검색의
            // 로딩 상태를 죽이고 isError 를 잘못 세운다(지도 쪽과 동일 패턴).
            if (e is CancellationException) throw e
            Log.w(TAG, "search failed: ${e.message}")
            if (loadingMore) {
                // 이미 보이는 목록은 그대로 두고, 다시 시도하면 같은 페이지를 다시 요청하도록 되돌린다
                pageLimit = (pageLimit - PAGE_SIZE).coerceAtLeast(PAGE_SIZE)
                _uiState.update { it.copy(isLoadingMore = false, loadMoreFailed = true) }
            } else {
                _uiState.update { it.copy(isLoading = false, hasLoaded = true, isLoadingMore = false, isError = true) }
            }
        }
    }

    /**
     * 에셋 DB 준비 후 위치 확보. 준비 실패는 [ListUiState.seedFailed] 로 드러낸다 — 검색 플로우는
     * 별도 코루틴이라 같은 이유(저장 공간 부족·파일 손상)로 isError 도 세우지만, 원인 안내는 이쪽이 맡는다.
     */
    private fun seedAndLocate() {
        viewModelScope.launch {
            _uiState.update { it.copy(seedFailed = false) }
            try {
                repository.ensureSeeded()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "에셋 DB 준비 실패", e)
                _uiState.update { it.copy(isLoading = false, seedFailed = true) }
                return@launch
            }
            seeded = true
            userLocation = locationProvider.lastLocation()
            // 콜드스타트 직후 lastLocation 은 흔히 null → 단발성 현재 위치로 보완한다.
            // (검색 플로우는 별도 launch 에서 돌아가므로 이 지연이 목록 로딩을 막지 않는다)
            if (userLocation == null) userLocation = locationProvider.currentLocation()
            _uiState.update { it.copy(hasLocation = userLocation != null) }
            initialLocateDone = true
            when {
                // 이름순: 다시 조회할 것 없이 이미 보이는 카드에 거리만 채운다
                // (아직 도는 조회는 끝날 때 위치를 다시 읽는다 — runSearch)
                !_uiState.value.sortByDistance ->
                    _uiState.update { it.copy(places = it.places.withDistancesFrom(userLocation)) }
                // 위치를 뒤늦게 확보했고 거리순 정렬이 켜져 있으면 거리 반영을 위해 재조회
                userLocation != null -> refreshSearch()
                // 프로세스 재생성으로 거리순이 복원됐는데 위치를 못 얻음: 칩만 켜진 채 전국 이름순이 나오고,
                // 0건이면 "내 주변 30km 안에 없어요" 라는 틀린 안내가 뜬다 → 거리순을 끄고 알린다
                else -> {
                    setSortByDistance(false)
                    _events.send(ListEvent.LocationUnavailable)
                }
            }
        }
    }

    /**
     * 목록 끝에 도달했을 때 다음 페이지를 이어 붙인다.
     * 로컬 DB 라 한도를 늘려 재조회하는 방식으로 충분하다(거리 정렬·영업중 필터가 조회 후
     * 후처리라 오프셋 기반 페이징과 맞지 않는다).
     */
    fun loadMore() {
        val s = _uiState.value
        if (s.isLoading || s.isLoadingMore || !s.canLoadMore) return
        pageLimit = (pageLimit + PAGE_SIZE).coerceAtMost(MAX_LIMIT)
        launchSearch(s.searchKey(), loadingMore = true)
    }

    private data class FetchResult(val places: List<Place>, val hasMore: Boolean)

    /** 거리가 비어 있는 카드에 [loc] 기준 거리를 채운다(거리순 조회는 저장소가 이미 채워 준다) */
    private fun List<Place>.withDistancesFrom(loc: UserLocation?): List<Place> =
        if (loc == null) this
        else map { if (it.distanceMeters != null) it else it.copy(distanceMeters = distanceMeters(loc.lat, loc.lng, it.lat, it.lng)) }

    /** 현재 검색 조건으로 즉시 재조회(위치 뒤늦은 확보·에러 후 재시도). */
    private fun refreshSearch() = launchSearch(_uiState.value.searchKey())

    private fun launchSearch(key: SearchKey, loadingMore: Boolean = false) {
        searchJob?.cancel()
        searchJob = viewModelScope.launch { runSearch(key, loadingMore) }
    }

    private fun ListUiState.searchKey() =
        SearchKey(query, selectedCategories, sortByDistance, openNowOnly, petFilters, myPetKg, region)

    /** 에러 상태에서 사용자가 "다시 시도" 를 눌렀을 때. */
    /** 오류 안내의 "다시 시도". DB 준비가 안 됐으면 준비부터 다시 하고, 검색도 재조회한다 */
    fun retry() {
        // 재시도는 처음부터 다시 불러오는 것 → 오류 화면 대신 스켈레톤을 보인다
        _uiState.update { it.copy(hasLoaded = false) }
        if (!seeded) seedAndLocate()
        refreshSearch()
    }

    fun onQueryChange(q: String) = _uiState.update { it.copy(query = q) }

    fun toggleCategory(category: PlaceCategory) = _uiState.update {
        val next = if (category in it.selectedCategories) it.selectedCategories - category
        else it.selectedCategories + category
        it.copy(selectedCategories = next)
    }

    fun clearCategories() = _uiState.update { it.copy(selectedCategories = emptySet()) }

    fun recordRecentSearch(query: String) = recentSearchStore.add(query)

    fun removeRecentSearch(query: String) = recentSearchStore.remove(query)

    fun clearRecentSearches() = recentSearchStore.clear()

    fun setSortByDistance(enabled: Boolean) =
        _uiState.update { it.copy(sortByDistance = enabled) }

    /**
     * "거리순" 칩을 눌렀는데 위치가 아직 없을 때(권한 방금 허용·위치 미확보) 호출.
     * 위치를 확보하면 거리순 정렬을 켜고, 실패하면 스낵바 안내 플래그를 올린다.
     */
    fun enableDistanceSortWithLocation() {
        viewModelScope.launch {
            if (userLocation == null) {
                userLocation = locationProvider.lastLocation() ?: locationProvider.currentLocation()
            }
            val has = userLocation != null
            _uiState.update { it.copy(hasLocation = has) }
            when {
                !has -> _events.send(ListEvent.LocationUnavailable)
                // SearchKey 변경으로 자동 재조회된다
                !_uiState.value.sortByDistance -> setSortByDistance(true)
                // 정렬은 이미 켜져 있었지만 위치가 이제 생김 → 거리 반영 재조회
                else -> refreshSearch()
            }
        }
    }

    /**
     * 화면이 다시 보일 때(탭 복귀·앱 복귀) 호출. 위치는 시작할 때 한 번만 잡으므로, 앱을 켜 둔 채 이동하면
     * 거리 표시와 "거리순"(내 주변 30km)이 출발지 기준으로 남는다. 눈에 띄게 움직였을 때만 다시 조회한다.
     * 나중에 시스템 설정에서 권한을 켜고 돌아온 경우(위치 없음 → 있음)도 여기서 거리가 채워진다.
     */
    fun refreshLocation() {
        if (!initialLocateDone) return
        viewModelScope.launch {
            val loc = locationProvider.lastLocation() ?: return@launch
            val prev = userLocation
            if (prev != null && distanceMeters(prev.lat, prev.lng, loc.lat, loc.lng) < LOCATION_REFRESH_METERS) return@launch
            userLocation = loc
            _uiState.update { it.copy(hasLocation = true) }
            refreshSearch()
        }
    }

    /**
     * 화면이 다시 보일 때(탭 복귀·앱 복귀) 호출. '영업 중'은 조회한 순간의 시각으로 걸러 둔 결과라, 켜 둔 채 오래
     * 있다 돌아오면 그사이 문 닫은 곳이 남고 문 연 곳이 빠진다(카드 배지는 분 단위로 바뀌어 "영업종료"인데 목록에 있다).
     * 마지막으로 거른 지 [OPEN_NOW_REFRESH_MS] 가 지났으면 다시 조회한다.
     */
    fun refreshOpenNowIfStale() {
        if (!_uiState.value.openNowOnly || _uiState.value.isLoading) return
        // 시계가 뒤로 간 경우(수동 변경)도 오래된 것으로 본다
        if (abs(clockMs() - openNowFilteredAtMs) >= OPEN_NOW_REFRESH_MS) refreshSearch()
    }

    fun setOpenNowOnly(enabled: Boolean) =
        _uiState.update { it.copy(openNowOnly = enabled) }

    fun togglePetFilter(filter: PetFilter) = _uiState.update {
        val next = if (filter in it.petFilters) it.petFilters - filter else it.petFilters + filter
        it.copy(petFilters = next)
    }

    /** '내 아이 가능' 칩에서 체중을 등록/수정하면 저장과 함께 필터를 켠다 (설정 화면과 같은 저장소) */
    fun setMyPetWeight(kg: Double) {
        petProfileStore.setWeight(kg)
        _uiState.update { it.copy(petFilters = it.petFilters + PetFilter.MY_PET) }
    }

    /** 빈 결과 복구 동선: 카테고리·동반 조건을 한 번에 되돌린다. */
    fun clearFilters() = _uiState.update {
        it.copy(selectedCategories = emptySet(), petFilters = emptySet())
    }

    /** 지역 브라우징 선택/해제(null). SearchKey 에 포함돼 자동 재조회된다 */
    fun setRegion(region: Region?) = _uiState.update { it.copy(region = region) }

    private var regionCountsJob: Job? = null

    /**
     * 지역 선택 시트가 열려 있는 동안 호출 — 개수는 데이터가 바뀌기 전까지 그대로라 한 번만 가져온다.
     * 시트는 rememberSaveable 이라 프로세스 복원 후에도 다시 열리므로 화면이 열림 상태를 키로 호출한다.
     */
    fun loadRegionCounts() {
        if (_uiState.value.regionCounts.isNotEmpty() || regionCountsJob?.isActive == true) return
        _uiState.update { it.copy(regionCountsError = false) }
        regionCountsJob = viewModelScope.launch {
            runCatching { repository.getRegionCounts() }
                .onSuccess { counts -> _uiState.update { it.copy(regionCounts = counts) } }
                .onFailure { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.w(TAG, "getRegionCounts failed: ${e.message}")
                    _uiState.update { it.copy(regionCountsError = true) }
                }
        }
    }

    /** 데이터 교체 후: 이미 불러 둔(또는 불러오는 중인) 지역 개수만 새로 받는다 */
    private fun reloadRegionCounts() {
        val wasLoaded = _uiState.value.regionCounts.isNotEmpty() || regionCountsJob?.isActive == true
        regionCountsJob?.cancel()
        _uiState.update { it.copy(regionCounts = emptyList()) }
        if (wasLoaded) loadRegionCounts()
    }

    fun toggleFavorite(place: Place) {
        viewModelScope.launch {
            // DAO 쓰기 예외(SQLiteFullException 등)를 삼키지 않으면 viewModelScope 의 미처리 예외로 앱이 죽는다
            runCatching { repository.toggleFavorite(place) }.onFailure { e ->
                if (e is CancellationException) throw e
                Log.w(TAG, "즐겨찾기 저장 실패", e)
                _events.send(ListEvent.FavoriteWriteFailed)
            }
        }
    }

    /** 검색어·필터·정렬을 SavedStateHandle 에 저장(프로세스 사망 대비). */
    private fun persist(key: SearchKey) {
        savedStateHandle[KEY_QUERY] = key.query
        savedStateHandle[KEY_CATEGORIES] = SavedFilters.categoriesToNames(key.categories)
        savedStateHandle[KEY_SORT_BY_DISTANCE] = key.sortByDistance
        savedStateHandle[KEY_OPEN_NOW_ONLY] = key.openNowOnly
        savedStateHandle[KEY_PET_FILTERS] = SavedFilters.petFiltersToNames(key.petFilters)
        savedStateHandle[KEY_REGION_SIDO] = key.region?.sido
        savedStateHandle[KEY_REGION_SIGUNGU] = key.region?.sigungu
    }

    companion object {
        private const val TAG = "ListViewModel"

        /** 한 페이지 크기와 총 상한. 상한에 닿으면 검색어·필터로 좁히도록 안내한다. */
        private const val SEARCH_DEBOUNCE_MS = 250L
        private const val PAGE_SIZE = 200
        private const val MAX_LIMIT = 2000

        private const val KEY_QUERY = "list_query"
        private const val KEY_CATEGORIES = "list_categories"
        private const val KEY_SORT_BY_DISTANCE = "list_sort_by_distance"
        private const val KEY_OPEN_NOW_ONLY = "list_open_now_only"
        private const val KEY_PET_FILTERS = "list_pet_filters"
        private const val KEY_REGION_SIDO = "list_region_sido"
        private const val KEY_REGION_SIGUNGU = "list_region_sigungu"

        /**
         * 거리순 정렬 반경(km). 전국 데이터를 거리순으로 나열하면 상한(200건) 안에서도 수십 km
         * 밖 결과가 섞여 "주변" 탐색 의도와 어긋난다. 광역시 하나를 덮는 수준으로 잡았다.
         */
        const val NEARBY_RADIUS_KM = 30.0

        /** '영업 중' 결과를 이만큼 지나 다시 보면 새로 거른다 */
        const val OPEN_NOW_REFRESH_MS = 5 * 60_000L
    }
}
