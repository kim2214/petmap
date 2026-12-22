package com.kimdev.petmap.ui.map

import kotlin.math.abs
import androidx.annotation.VisibleForTesting
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kimdev.petmap.core.common.Constants
import com.kimdev.petmap.core.common.DefaultDispatcher
import com.kimdev.petmap.core.location.LocationProvider
import com.kimdev.petmap.core.location.UserLocation
import com.kimdev.petmap.data.local.PetProfileStore
import com.kimdev.petmap.data.local.RecentSearchStore
import com.kimdev.petmap.domain.model.GeoClusterCell
import com.kimdev.petmap.domain.model.PetFilter
import com.kimdev.petmap.domain.model.Place
import com.kimdev.petmap.domain.model.GeoBounds
import com.kimdev.petmap.domain.model.PlaceCategory
import com.kimdev.petmap.domain.model.Region
import com.kimdev.petmap.domain.model.RegionCount
import com.kimdev.petmap.domain.repository.PlaceRepository
import com.kimdev.petmap.domain.util.OpeningHours
import com.kimdev.petmap.ui.common.SavedFilters
import com.kimdev.petmap.ui.navigation.Routes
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
import kotlinx.coroutines.flow.collectLatest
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

data class MapUiState(
    val isSeeding: Boolean = true,
    /** 에셋 DB 준비(복사/open) 실패 → 전면 오류 안내 + 재시도. 조회는 성공할 때까지 막는다 */
    val seedFailed: Boolean = false,
    val isLoading: Boolean = false,
    val clusters: List<MapCluster> = emptyList(),
    val selectedCategories: Set<PlaceCategory> = emptySet(),
    /** 반려동물 동반 조건 (모든 크기/실내/실외). 여러 개면 AND, SQL 단계에서 걸린다 */
    val petFilters: Set<PetFilter> = emptySet(),
    /** 설정에 등록한 내 반려견 체중(kg). null 이면 '내 아이 가능' 칩이 등록 다이얼로그를 먼저 띄운다 */
    val myPetKg: Double? = null,
    /**
     * 영업 중인 곳만. 영업시간은 SQL 이 아니라 [OpeningHours] 로 판정하므로 개별 마커(고줌·검색 마커·셀 펼치기)에만
     * 걸리고, 저줌 집계 클러스터 개수에는 반영되지 않는다 → [isAggregated] 일 때 화면이 "확대하면 적용" 안내를 띄운다.
     */
    val openNowOnly: Boolean = false,
    /** 지금 지도가 저줌 집계 클러스터(개수만)로 그려져 있다 */
    val isAggregated: Boolean = false,
    /** 지역 선택 시트용 개수. 시트를 처음 열 때 채워진다(비어 있으면 로딩 중) */
    val regionCounts: List<RegionCount> = emptyList(),
    /** 지역 개수 조회 실패 — 시트가 무한 로딩 대신 재시도를 보인다 */
    val regionCountsError: Boolean = false,
    val favoriteIds: Set<String> = emptySet(),
    val searchQuery: String = "",
    val searchResults: List<Place> = emptyList(),
    /** [searchResults] 가 답한 검색어(trim). 지금 검색어와 다르면 아직 조회 전·조회 중이라 "결과 없음"을 말할 수 없다 */
    val searchResultsFor: String? = null,
    val recentSearches: List<String> = emptyList(),
    /** 지도를 충분히 이동/축소해 현재 표시 데이터가 오래된 상태 → "이 지역에서 다시 검색" 노출 */
    val canResearch: Boolean = false,
    /**
     * 검색 확정(키보드 검색 키) 상태: 뷰포트 조회 대신 검색 결과 전체를 마커로 보여준다.
     * 카메라를 움직여도 재조회하지 않고 로컬 재클러스터링만 한다. 검색어를 지우면 해제.
     */
    val searchMarkers: SearchMarkers? = null,
) {
    /**
     * 자동완성 자리에 "검색 결과가 없어요"를 보일지. 지금 검색어의 조회가 끝나 0건일 때만 —
     * 글자를 치자마자(디바운스·조회 중) 띄우면 결과가 있는 검색어에도 안내가 깜빡인다.
     * 확정된 검색어(마커 표시 중)는 결과가 지도에 있으니 제외한다.
     */
    val showNoSearchResults: Boolean
        get() {
            val q = searchQuery.trim()
            return q.isNotEmpty() && searchResults.isEmpty() && searchResultsFor == q && searchMarkers?.query != q
        }
}

/** 지도에 뿌린 검색 결과 요약 (칩 아래 안내 pill) */
data class SearchMarkers(val query: String, val count: Int, val truncated: Boolean)

/**
 * 지도 화면의 일회성 이벤트.
 *
 * 상태(UiState)에 담고 화면이 consume 하는 방식은 위험하다. consume 이 상태를 되돌리면
 * `LaunchedEffect(state.flag)` 의 키가 바뀌어 실행 중인 코루틴이 취소되고, 스낵바처럼
 * 완료까지 suspend 하는 작업이 조용히 사라진다(실제로 발생했던 버그).
 */
sealed interface MapEvent {
    /** "지도에서 보기"로 지정된 장소로 카메라 이동 + 미리보기 */
    data class FocusPlace(val place: Place) : MapEvent
    /** 지도 첫 진입 시 현재 위치로 카메라 1회 이동 */
    data class MoveToLocation(val location: UserLocation) : MapEvent
    /** 조회 결과 0건 안내 */
    data object NoResults : MapEvent
    /** 조회 실패 안내 (재시도 액션 동반) — 실패를 숨기면 빈 지도가 "데이터 없음"으로 오해된다 */
    data object LoadFailed : MapEvent
    /** 저줌 집계 클러스터를 셀 범위 재조회로 펼친 결과 → 장소 목록 시트 표시 */
    data class ExpandCluster(val places: List<Place>) : MapEvent
    /** 검색 결과 전체가 보이도록 카메라를 결과 범위에 맞춤 */
    data class FitPlaces(val places: List<Place>) : MapEvent
    /** 지역 선택: 그 지역 장소 범위로 카메라를 맞추고, 도착 후 재조회한다 */
    data class FitRegion(val region: Region, val bounds: GeoBounds) : MapEvent
    /** 지역 선택했지만 장소가 없음 */
    data class RegionEmpty(val region: Region) : MapEvent
    /** 즐겨찾기 쓰기 실패(저장 공간 부족·DB I/O 오류) — 하트는 그대로, 스낵바로만 알린다 */
    data object FavoriteWriteFailed : MapEvent
}

@OptIn(FlowPreview::class)
@HiltViewModel
class MapViewModel @Inject constructor(
    private val repository: PlaceRepository,
    private val recentSearchStore: RecentSearchStore,
    private val petProfileStore: PetProfileStore,
    private val locationProvider: LocationProvider,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {

    // 프로세스 사망 후에도 카테고리·동반 조건 필터를 복원한다.
    private val _uiState = MutableStateFlow(
        MapUiState(
            selectedCategories = SavedFilters.namesToCategories(savedStateHandle[KEY_CATEGORIES]),
            petFilters = SavedFilters.namesToPetFilters(savedStateHandle[KEY_PET_FILTERS]),
            myPetKg = petProfileStore.weightKg.value,
            openNowOnly = savedStateHandle[KEY_OPEN_NOW] ?: false,
        )
    )
    val uiState: StateFlow<MapUiState> = _uiState.asStateFlow()

    // 화면이 없는 동안(탭 전환 등) 발생한 이벤트는 버퍼에서 대기하다 재진입 시 전달된다.
    private val _events = Channel<MapEvent>(Channel.BUFFERED)
    val events: Flow<MapEvent> = _events.receiveAsFlow()

    // 미리보기 시트의 거리 표시용 사용자 위치. 없으면(권한 거부 등) 거리만 생략된다.
    private val _userLocation = MutableStateFlow<UserLocation?>(null)
    val userLocation: StateFlow<UserLocation?> = _userLocation.asStateFlow()

    // 바텀시트 대상(마커 미리보기 / 겹친 클러스터 목록). 화면의 remember 에 두면 회전·글자 크기 변경으로
    // Activity 가 재생성될 때 시트가 사라지고, 포커스 지도의 미리보기는 이벤트가 다시 오지 않아 복구되지 않는다.
    private val _previewPlace = MutableStateFlow<Place?>(null)
    val previewPlace: StateFlow<Place?> = _previewPlace.asStateFlow()

    private val _clusterList = MutableStateFlow<List<Place>?>(null)
    val clusterList: StateFlow<List<Place>?> = _clusterList.asStateFlow()

    /** 미리보기 시트 열기(null 이면 닫기) */
    fun showPreview(place: Place?) {
        _previewPlace.value = place
        // 길찾기·전화로 나갔다 프로세스가 재생성돼도 보던 장소의 시트가 다시 열리게 한다
        savedStateHandle[KEY_PREVIEW] = place?.id
    }

    /** 클러스터 목록 시트 열기(null 이면 닫기) */
    fun showClusterList(places: List<Place>?) {
        _clusterList.value = places
    }

    /**
     * 원격 갱신 후 열려 있는 시트의 장소를 새 데이터로 바꾼다. 데이터에서 빠진 장소는 시트에서 뺀다
     * (미리보기는 닫고, 클러스터 목록은 남은 장소만 — 하나도 없으면 닫는다).
     * 조회 중에 사용자가 시트를 닫거나 다른 장소를 열었으면 덮어쓰지 않는다.
     */
    private suspend fun refreshOpenSheets() {
        _previewPlace.value?.let { open ->
            val fresh = runCatching { repository.getPlaces(listOf(open.id)) }.getOrNull() ?: return@let
            _previewPlace.compareAndSet(open, fresh.firstOrNull())
        }
        _clusterList.value?.let { open ->
            val fresh = runCatching { repository.getPlaces(open.map { it.id }) }.getOrNull() ?: return@let
            _clusterList.compareAndSet(open, fresh.ifEmpty { null })
        }
    }

    // 현재 카메라 위치. 프로세스 재생성 뒤에는 저장해 둔 마지막 위치에서 시작한다 — 화면은 카메라를 Saver 로
    // 복원하지만 그 위치가 여기 전달되는 것은 디바운스(180ms) 뒤라, DB 가 이미 준비된 재생성에서는 첫 조회가 그보다
    // 먼저 기본 위치(서울)로 나갔다. 복원된 줌이 같은 반경 버킷이면 재조회도 없어 빈 지도 + "다시 검색"만 남았다.
    private val savedCamera: DoubleArray? = savedStateHandle.get<DoubleArray>(KEY_CAMERA)?.takeIf { it.size == 3 }
    private var lastCenterLat = savedCamera?.get(0) ?: Constants.DEFAULT_LAT
    private var lastCenterLng = savedCamera?.get(1) ?: Constants.DEFAULT_LNG
    private var lastZoom = savedCamera?.get(2) ?: Constants.DEFAULT_ZOOM
    // 데이터를 마지막으로 조회한 위치
    private var loadedCenterLat = Constants.DEFAULT_LAT
    private var loadedCenterLng = Constants.DEFAULT_LNG
    private var loadedZoom = Constants.DEFAULT_ZOOM
    private var places: List<Place> = emptyList()
    // 카메라 이동 시 재클러스터링 잡. 연속 이동하면 이전 계산을 취소하고 최신 것만 반영.
    private var clusterJob: Job? = null
    // 지금 화면의 clusters 를 만든 입력(장소 목록 인스턴스, 줌). 격자는 절대 좌표·장소 평균 위도·줌으로만
    // 정해져 카메라 중심과 무관하다 → 같은 줌에서의 팬(Follow 모드의 GPS 지터 포함)은 결과가 같아 생략한다.
    private var clusteredPlaces: List<Place>? = null
    private var clusteredZoom = Double.NaN
    // 데이터 조회 잡. 취소하지 않으면 먼저 시작한 조회가 늦게 끝나 오래된 결과가 최신을 덮어쓴다.
    private var fetchJob: Job? = null
    // 검색 확정(마커 모드 진입/갱신) 잡. fetchJob 과 별도로 들어야 clearSearch 가 "진행 중인 검색"만
    // 정확히 취소할 수 있다 — 취소하지 않으면 ✕ 를 누른 뒤에 결과가 도착해 빈 검색창 + 마커 모드가 된다.
    private var searchJob: Job? = null
    // 첫 진입 현재 위치 이동을 이미 처리했는지(중복 이동 방지). 프로세스 재생성 후에도 남아야 한다 —
    // 화면은 보던 카메라를 복원하는데 이 값만 잊으면 복원 직후 내 위치로 다시 날아간다.
    private var initialLocationHandled: Boolean
        get() = savedStateHandle[KEY_INITIAL_LOCATION_HANDLED] ?: false
        set(value) { savedStateHandle[KEY_INITIAL_LOCATION_HANDLED] = value }
    // "지도에서 보기"로 push 된 지도인가(라우트 인자). 있으면 초기 현재 위치 이동을 양보하고
    // 첫 조회를 그 장소 주변으로 한다. 프로세스 사망 복원 시에도 같은 장소를 다시 비춘다.
    private val focusPlaceId: String? = savedStateHandle[Routes.MAP_ARG_FOCUS]
    private val focusRequested: Boolean get() = focusPlaceId != null
    private var initialFocusHandled = false
    // 첫 진입 현재 위치 조회 잡. 위치를 기다리는 동안(최대 8초) 화면이 다시 들어와도(회전·탭 전환) 조회를 하나 더
    // 시작하지 않는다 — 둘 다 끝나면 카메라가 두 번 날아간다.
    private var initialLocationJob: Job? = null
    // 사용자가 지도를 직접 움직이게 한 횟수(검색 확정·지역 선택·이 지역에서 다시 검색·자동완성 선택).
    // 위치를 기다리는 사이에 늘었으면 뒤늦게 내 위치로 날아가지 않는다.
    private var userMoves = 0

    /**
     * 이 지도가 특정 장소를 비추기 위해 push 된 것인지. 화면은 이 경우 첫 진입 Follow(내 위치 추적)를
     * 켜지 않는다 — 켜면 위치 소스가 카메라를 내 위치로 끌고 가 포커스 이동을 덮어쓴다.
     */
    val hasFocusTarget: Boolean get() = focusRequested

    init {
        seed()
        // 거리 표시용 마지막 위치(권한 없으면 null). 카메라 이동과 무관하게 조용히 확보한다.
        viewModelScope.launch {
            _userLocation.value = locationProvider.lastLocation()
        }
        viewModelScope.launch {
            repository.observeFavoriteIds().collect { ids ->
                _uiState.update { it.copy(favoriteIds = ids) }
            }
        }
        // 검색어 변경 → 디바운스 후 자동완성 결과 조회
        viewModelScope.launch {
            _uiState.map { it.searchQuery }
                .distinctUntilChanged()
                .debounce(250)
                // collectLatest: 조회 중 검색어가 바뀌면 이전 조회를 취소한다 — 순차 collect 는 끝난 조회 결과를
                // 검색어와 무관하게 저장해, ✕ 로 비우거나 결과를 고른 직후 옛 목록이 뒤늦게 다시 떴다.
                .collectLatest { q ->
                    // 검색 실패로 collector 가 취소되면 자동완성이 영구 중단되므로 예외를 흡수한다.
                    // 확정된 검색어(마커로 표시 중)와 같으면 자동완성 목록을 다시 띄우지 않는다.
                    val results = if (q.isBlank() || q.trim() == _uiState.value.searchMarkers?.query) emptyList()
                    else runCatching { repository.search(q.trim(), limit = 8) }
                        .onFailure { Log.w(TAG, "search failed: ${it.message}") }
                        .getOrDefault(emptyList())
                    // 취소 지점 없이 끝난 조회라도 그 사이 검색어가 바뀌었으면(디바운스 전) 버린다
                    // 확정 검색(submitSearch)이 도는 중이면 자동완성을 띄우지 않는다 — 마지막 글자 직후 검색 키를
                    // 누르면 디바운스가 그 뒤에 터져, 마커 결과 위에 자동완성 목록이 다시 올라왔다
                    _uiState.update {
                        // 조회하는 사이 같은 검색어가 마커로 확정됐어도(검색 키 직후·프로세스 재생성 복원) 띄우지 않는다
                        if (it.searchQuery.trim() == q.trim() && searchJob?.isActive != true &&
                            it.searchMarkers?.query != q.trim()
                        ) {
                            it.copy(searchResults = results, searchResultsFor = q.trim())
                        } else {
                            it
                        }
                    }
                }
        }
        // 최근 검색어 관찰
        viewModelScope.launch {
            recentSearchStore.recent.collect { list ->
                _uiState.update { it.copy(recentSearches = list) }
            }
        }
        // 필터 변경 시 저장(프로세스 사망 대비)
        viewModelScope.launch {
            _uiState.map { it.selectedCategories }
                .distinctUntilChanged()
                .onEach { savedStateHandle[KEY_CATEGORIES] = SavedFilters.categoriesToNames(it) }
                .collect {}
        }
        viewModelScope.launch {
            _uiState.map { it.petFilters }
                .distinctUntilChanged()
                .onEach { savedStateHandle[KEY_PET_FILTERS] = SavedFilters.petFiltersToNames(it) }
                .collect {}
        }
        // 원격 갱신으로 데이터가 바뀌면 지금 보이는 마커(검색 마커 모드면 같은 검색어)와 지역 개수를 다시 받는다
        viewModelScope.launch {
            repository.dataVersion.drop(1).collect {
                fetch()
                reloadRegionCounts()
                refreshOpenSheets()
            }
        }
        // 설정에서 체중이 바뀌면(등록 해제 포함) '내 아이' 필터가 켜진 경우 재조회한다
        viewModelScope.launch {
            petProfileStore.weightKg.drop(1).collect { kg ->
                val wasOn = PetFilter.MY_PET in _uiState.value.petFilters
                _uiState.update {
                    it.copy(myPetKg = kg, petFilters = if (kg == null) it.petFilters - PetFilter.MY_PET else it.petFilters)
                }
                if (wasOn) fetch()
            }
        }
    }

    /** 화면이 다시 보일 때 호출: 미리보기 시트의 거리 기준 위치를 최신으로 (카메라는 건드리지 않는다) */
    fun refreshLocation() {
        viewModelScope.launch {
            locationProvider.lastLocation()?.let { _userLocation.value = it }
        }
    }

    /**
     * 지도 첫 진입 시 위치 권한이 허용된 경우 현재 위치로 카메라를 1회 이동한다.
     * 권한 확인은 호출 측(UI)이 하고, 여기선 위치를 얻지 못하면(null) 아무 것도 하지 않는다.
     * "지도에서 보기"로 특정 장소를 포커스 중이면 그쪽을 우선하고 초기 이동은 건너뛴다.
     */
    fun moveToCurrentLocationOnce() {
        if (initialLocationHandled || focusRequested) return
        if (initialLocationJob?.isActive == true) return
        val movesAtRequest = userMoves
        initialLocationJob = viewModelScope.launch {
            val loc = locationProvider.lastLocation() ?: locationProvider.currentLocation() ?: return@launch
            _userLocation.value = loc
            // 위치 조회 중에 포커스 요청이 들어왔다면 카메라 이동을 양보한다.
            if (focusRequested) return@launch
            // 위치를 실제로 얻었을 때만 처리 완료로 표시 → 첫 시도에서 못 얻어도 다음 기회에 재시도.
            initialLocationHandled = true
            // 기다리는 사이 사용자가 검색하거나 지역을 골랐으면 그 화면을 둔다 — 지금 내 위치로 날아가면
            // 방금 띄운 검색 결과가 화면 밖으로 나간다. 내 위치는 위치 버튼으로 언제든 갈 수 있다.
            if (userMoves != movesAtRequest) return@launch
            _events.send(MapEvent.MoveToLocation(loc))
        }
    }

    fun toggleFavorite(place: Place) {
        viewModelScope.launch {
            // DAO 쓰기 예외(SQLiteFullException 등)를 삼키지 않으면 viewModelScope 의 미처리 예외로 앱이 죽는다
            runCatching { repository.toggleFavorite(place) }.onFailure { e ->
                if (e is CancellationException) throw e
                Log.w(TAG, "즐겨찾기 저장 실패", e)
                _events.send(MapEvent.FavoriteWriteFailed)
            }
        }
    }

    fun onSearchQueryChange(q: String) {
        // 백스페이스로 검색어를 다 지우는 것도 ✕ 와 같은 해제다 — 마커 모드(또는 진행 중인 검색 확정)를
        // 남기면 빈 검색창 + pill 만 남고 "다시 검색"·뒤로가기 어느 쪽으로도 빠져나올 수 없다.
        if (q.isBlank() && (_uiState.value.searchMarkers != null || searchJob?.isActive == true)) {
            clearSearch()
            return
        }
        _uiState.update { it.copy(searchQuery = q) }
    }

    /** @param refetch 마커를 내린 뒤 뷰포트 조회로 복귀할지. 곧이어 다른 경로가 조회할 때(지역 선택)는 false */
    fun clearSearch(refetch: Boolean = true) {
        val hadMarkers = _uiState.value.searchMarkers != null
        val hadPendingSearch = searchJob?.isActive == true
        searchJob?.cancel()
        savedStateHandle[KEY_SEARCH] = null
        _uiState.update {
            it.copy(
                searchQuery = "",
                searchResults = emptyList(),
                searchResultsFor = null,
                searchMarkers = null,
                // 진행 중이던 검색 확정을 취소했으면 그 잡이 켠 로딩도 함께 내린다
                isLoading = if (hadPendingSearch && !hadMarkers) false else it.isLoading,
            )
        }
        // 검색 마커를 내리면 원래의 뷰포트 조회로 복귀한다
        if (hadMarkers && refetch) fetch()
    }

    /**
     * 검색 확정: 검색어에 맞는 장소 전체(상한 [SEARCH_MARKERS_LIMIT])를 마커로 뿌린다. 자동완성(상위
     * 8건 중 하나 선택)과 달리 "근처 동물병원 전부"처럼 결과를 한눈에 비교할 때 쓴다.
     * 카테고리·동반 조건 필터는 SQL 단계에서 함께 걸린다(상한 전에 걸려야 결과가 유실되지 않는다).
     *
     * @param fitCamera 결과 범위로 카메라를 맞출지. 키보드 검색 키에서는 true, 마커 모드 중 필터
     *   토글·재시도로 같은 검색어를 다시 뿌릴 때는 false — 사용자가 줌인해 보던 곳에서 전국 뷰로 튀지 않게.
     */
    fun submitSearch(rawQuery: String, fitCamera: Boolean = true) {
        val query = rawQuery.trim()
        if (query.isBlank()) return
        userMoves++
        fetchJob?.cancel()
        searchJob?.cancel()
        clusterJob?.cancel()
        searchJob = viewModelScope.launch {
            // 자동완성 목록을 내리되 "결과 없음"은 이 검색의 답이 올 때까지 말하지 않는다
            _uiState.update { it.copy(isLoading = true, searchResults = emptyList(), searchResultsFor = null) }
            runCatching {
                repository.search(
                    query,
                    _uiState.value.selectedCategories,
                    _uiState.value.petFilters,
                    myPetKg = _uiState.value.myPetKg,
                    limit = SEARCH_MARKERS_LIMIT + 1,
                )
            }.onSuccess { found ->
                val truncated = found.size > SEARCH_MARKERS_LIMIT
                // 영업중 필터가 켜져 있으면 검색 결과가 있어도 지금 영업 중인 곳이 없을 수 있다
                val shown = found.take(SEARCH_MARKERS_LIMIT).openNowFiltered()
                if (shown.isEmpty()) {
                    val reapplying = _uiState.value.searchMarkers != null
                    if (reapplying) {
                        // 마커 모드에서 필터를 바꿔 같은 검색어를 다시 뿌렸는데 0건: 옛 필터의 마커·pill 이
                        // 남아 있으면 "필터는 동물병원인데 지도엔 카페" 가 된다 → 마커를 비우고 0곳으로 알린다
                        places = emptyList()
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                clusters = emptyList(),
                                canResearch = false,
                                isAggregated = false,
                                searchMarkers = SearchMarkers(query, 0, truncated = false),
                            )
                        }
                        savedStateHandle[KEY_SEARCH] = query
                    } else {
                        // 최초 확정이 0건이면 마커 모드에 들어가지 않는다 — 보던 마커를 지우고 "0곳 표시 중"을
                        // 띄우는 대신 자동완성의 "검색 결과가 없어요" 안내 + NoResults 스낵바만으로 충분하다
                        _uiState.update { it.copy(isLoading = false, searchResultsFor = query) }
                    }
                    _events.send(MapEvent.NoResults)
                    return@onSuccess
                }
                places = shown
                val clusters = clusterAtCurrentZoom(shown)
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        clusters = clusters,
                        canResearch = false,
                        isAggregated = false,
                        searchMarkers = SearchMarkers(query, shown.size, truncated),
                    )
                }
                // 마커 모드는 프로세스 재생성 뒤에도 이어진다(목록 탭이 검색어를 복원하는 것과 같게)
                savedStateHandle[KEY_SEARCH] = query
                if (fitCamera) _events.send(MapEvent.FitPlaces(shown))
            }.onFailure { e ->
                if (e is CancellationException) throw e
                Log.w(TAG, "search markers failed: ${e.message}")
                _uiState.update { it.copy(isLoading = false) }
                _events.send(MapEvent.LoadFailed)
            }
        }
    }

    /** 검색 확정(결과 선택 등) 시 최근 검색어로 저장 */
    fun recordRecentSearch(query: String) = recentSearchStore.add(query)

    fun removeRecentSearch(query: String) = recentSearchStore.remove(query)

    fun clearRecentSearches() = recentSearchStore.clear()

    /**
     * 카메라가 이동/줌될 때마다 호출.
     * - 이미 불러온 장소들을 새 줌에 맞게 **로컬에서만** 재클러스터링(데이터 재조회 없음).
     * - 마지막 조회 지점에서 충분히 멀어지거나 조회 반경이 달라지면 "다시 검색" 버튼을 노출.
     */
    /**
     * 에셋 DB 준비. 실패하면 [MapUiState.seedFailed] 로 전면 안내하고 조회를 시작하지 않는다
     * (실패 원인은 대개 저장 공간 부족·파일 손상이라 조회도 같은 이유로 실패한다).
     */
    private fun seed() {
        viewModelScope.launch {
            _uiState.update { it.copy(isSeeding = true, seedFailed = false) }
            try {
                repository.ensureSeeded()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "에셋 DB 준비 실패", e)
                _uiState.update { it.copy(isSeeding = false, seedFailed = true) }
                return@launch
            }
            _uiState.update { it.copy(isSeeding = false) }
            applyInitialFocus()
            restorePreview()
            val savedSearch = savedStateHandle.get<String>(KEY_SEARCH)
            if (savedSearch.isNullOrBlank() || _uiState.value.searchMarkers != null) {
                fetch()
            } else {
                // 프로세스 재생성: 보던 검색 결과를 다시 뿌린다. 카메라는 화면이 복원하므로 맞추지 않는다.
                _uiState.update { it.copy(searchQuery = savedSearch) }
                submitSearch(savedSearch, fitCamera = false)
            }
        }
    }

    /**
     * 라우트 인자로 받은 포커스 장소가 있으면 첫 조회 위치를 그 장소로 잡고 카메라 이동 이벤트를 보낸다.
     * 조회는 뒤이은 [fetch] 한 번으로 끝난다(화면은 이 이벤트에서 재조회하지 않는다).
     */
    private suspend fun applyInitialFocus() {
        val id = focusPlaceId ?: return
        if (initialFocusHandled) return
        initialFocusHandled = true
        val place = runCatching { repository.getPlace(id) }.getOrNull() ?: return
        lastCenterLat = place.lat
        lastCenterLng = place.lng
        lastZoom = FOCUS_ZOOM
        _events.send(MapEvent.FocusPlace(place))
    }

    /** 프로세스 재생성 전에 열려 있던 미리보기 시트를 다시 연다. 그 사이 다른 시트가 열렸으면 두지 않는다. */
    private suspend fun restorePreview() {
        val id = savedStateHandle.get<String>(KEY_PREVIEW) ?: return
        if (_previewPlace.value != null) return
        val place = runCatching { repository.getPlace(id) }.getOrNull()
        if (place == null) savedStateHandle[KEY_PREVIEW] = null else _previewPlace.compareAndSet(null, place)
    }

    /** 준비 실패 안내의 "다시 시도" — 공간 확보 후 재시도하면 Room 이 에셋 복사를 다시 시도한다 */
    fun retrySeeding() {
        if (_uiState.value.seedFailed) seed()
    }

    /** 카메라 위치를 기억한다(프로세스 사망 대비 저장 포함) */
    private fun rememberCamera(centerLat: Double, centerLng: Double, zoom: Double) {
        lastCenterLat = centerLat
        lastCenterLng = centerLng
        lastZoom = zoom
        savedStateHandle[KEY_CAMERA] = doubleArrayOf(centerLat, centerLng, zoom)
    }

    fun onCameraMove(centerLat: Double, centerLng: Double, zoom: Double) {
        rememberCamera(centerLat, centerLng, zoom)
        if (_uiState.value.isSeeding || _uiState.value.seedFailed) return

        // 줌 버킷이 바뀌면 조회 반경과 집계 격자 크기가 달라져, 지금 표시 중인 개수 자체가 의미를
        // 잃는다(예: 12km 격자로 센 개수를 4km 뷰에 그대로 남기면 오정보). 로컬 DB 쿼리라 비용이
        // 낮으므로 이 경우만 자동 재조회하고, 같은 줌에서의 팬 이동은 "다시 검색" 버튼을 유지한다.
        // 검색 확정이 진행 중이면 재조회하지 않는다 — fetch() 가 searchJob 을 취소해, 핀치 직후 검색 키를 누르면
        // 검색이 조용히 사라졌다(스낵바도 없이 자동완성만 다시 뜸). 결과가 오면 FitPlaces 가 카메라를 다시 잡는다.
        val searching = searchJob?.isActive == true
        if (_uiState.value.searchMarkers == null && !searching && radiusForZoom(zoom) != radiusForZoom(loadedZoom)) {
            fetch()
            return
        }

        // 검색 마커 모드: 결과 집합이 고정이라 "다시 검색"은 의미가 없다 — 재클러스터링만 한다
        val stale = _uiState.value.searchMarkers == null && isResearchNeeded(
            loadedCenterLat, loadedCenterLng, loadedZoom,
            centerLat, centerLng, zoom,
        )
        // 저줌 집계 모드에선 개별 좌표를 갖고 있지 않아(places 비어 있음) 로컬 재클러스터링이 불가하다.
        // 이 경우(또는 결과 없음) 기존 클러스터를 유지하고 "다시 검색" 노출 여부만 갱신한다.
        if (places.isEmpty()) {
            _uiState.update { it.copy(canResearch = stale) }
            return
        }
        // 조회(필터 변경 등)가 진행 중이면 옛 places 로 다시 묶지 않는다 — 조회가 먼저 끝나 새 결과를 올린 뒤
        // 이 잡이 늦게 끝나면 필터 적용 전 마커로 덮어쓴다. 조회 결과는 완료 시점의 줌으로 묶이므로 생략해도 된다.
        if (fetchJob?.isActive == true || searching) return
        // 클러스터링(최대 수백 개 좌표 연산)은 백그라운드에서 수행해 지도 제스처 중 메인 스레드 부담을 줄인다.
        val snapshot = places
        if (snapshot === clusteredPlaces && zoom == clusteredZoom) {
            if (_uiState.value.canResearch != stale) _uiState.update { it.copy(canResearch = stale) }
            return
        }
        clusterJob?.cancel()
        clusterJob = viewModelScope.launch {
            val clusters = withContext(defaultDispatcher) { clusterPlaces(snapshot, zoom) }
            clusteredPlaces = snapshot
            clusteredZoom = zoom
            _uiState.update { it.copy(clusters = clusters, canResearch = stale) }
        }
    }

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
                    if (e is CancellationException) throw e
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

    /**
     * 지역 선택: 지도는 뷰포트 조회라 필터를 거는 대신 그 지역 장소 범위로 카메라를 옮긴다.
     * 검색 마커 모드였다면 해제한다(고정 결과 집합 위에서 지역 이동은 뜻이 없다).
     */
    fun selectRegion(region: Region) {
        userMoves++
        viewModelScope.launch {
            val bounds = runCatching { repository.getRegionBounds(region) }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    Log.w(TAG, "getRegionBounds failed: ${e.message}")
                }
                .getOrNull()
            if (bounds == null) {
                _events.send(MapEvent.RegionEmpty(region))
                return@launch
            }
            // 카메라가 지역에 도착하면 FitRegion 처리부가 researchHere 로 조회한다 — 여기서 또 조회하면
            // 현재 화면 기준 조회가 하나 더 나갔다가 곧바로 취소된다(로딩 깜빡임·DB 낭비)
            if (_uiState.value.searchMarkers != null) clearSearch(refetch = false)
            _events.send(MapEvent.FitRegion(region, bounds))
        }
    }

    /** "이 지역에서 다시 검색" — 현재 카메라 위치 기준으로 데이터 재조회 */
    fun researchHere(centerLat: Double, centerLng: Double, zoom: Double) {
        userMoves++
        rememberCamera(centerLat, centerLng, zoom)
        fetch()
    }

    fun toggleCategory(category: PlaceCategory) {
        _uiState.update {
            val next = if (category in it.selectedCategories) it.selectedCategories - category
            else it.selectedCategories + category
            it.copy(selectedCategories = next)
        }
        fetch()
    }

    fun clearCategories() {
        _uiState.update { it.copy(selectedCategories = emptySet()) }
        fetch()
    }

    fun toggleOpenNow() {
        _uiState.update { it.copy(openNowOnly = !it.openNowOnly) }
        savedStateHandle[KEY_OPEN_NOW] = _uiState.value.openNowOnly
        fetch()
    }

    /** 지금 시각(ms). 테스트가 시간을 흘려보낼 수 있게 바꿔 끼운다 */
    @VisibleForTesting
    internal var clockMs: () -> Long = System::currentTimeMillis

    /** '영업 중' 필터로 마지막으로 거른 시각 ([refreshOpenNowIfStale]) */
    private var openNowFilteredAtMs = 0L

    /**
     * 화면이 다시 보일 때 호출. '영업 중'은 조회한 순간의 시각으로 걸러 둔 결과라, 켜 둔 채 오래 있다 돌아오면
     * 그사이 문 닫은 곳이 남고 문 연 곳이 빠진다. 마지막으로 거른 지 [OPEN_NOW_REFRESH_MS] 가 지났으면 보고 있던
     * 범위(검색 마커 모드면 그 검색어)를 다시 조회한다. "다시 검색" 대기 중이면 사용자가 누를 때 새로 걸러지므로 둔다.
     */
    fun refreshOpenNowIfStale() {
        val state = _uiState.value
        if (!state.openNowOnly || state.isLoading || state.canResearch) return
        if (abs(clockMs() - openNowFilteredAtMs) < OPEN_NOW_REFRESH_MS) return
        // 저줌 집계 경로는 장소를 하나씩 거르지 않아 시각을 남기지 않는다 — 여기서 남겨야 복귀할 때마다 다시 조회하지 않는다
        openNowFilteredAtMs = clockMs()
        fetch()
    }

    /** '영업 중' 필터가 켜져 있으면 지금 영업 중이라고 확실한 곳만 남긴다(정보 없음·판단불가는 제외 — 목록과 같은 정책) */
    private fun List<Place>.openNowFiltered(): List<Place> {
        if (!_uiState.value.openNowOnly) return this
        val now = LocalDateTime.now()
        openNowFilteredAtMs = clockMs()
        return filter { OpeningHours.isOpenNow(it.operatingTime, it.closedDays, now) == true }
    }

    fun togglePetFilter(filter: PetFilter) {
        _uiState.update {
            val next = if (filter in it.petFilters) it.petFilters - filter else it.petFilters + filter
            it.copy(petFilters = next)
        }
        fetch()
    }

    /** '내 아이 가능' 칩에서 체중을 등록/수정하면 저장과 함께 필터를 켠다 (설정 화면과 같은 저장소) */
    fun setMyPetWeight(kg: Double) {
        petProfileStore.setWeight(kg)
        _uiState.update { it.copy(myPetKg = kg, petFilters = it.petFilters + PetFilter.MY_PET) }
        fetch()
    }

    /** 현재 카메라 위치 기준으로 DB 조회 후 클러스터링. canResearch 해제. */
    private fun fetch() {
        if (_uiState.value.isSeeding || _uiState.value.seedFailed) return
        // 검색 마커 모드에서 필터가 바뀌면 같은 검색어로 결과를 다시 뿌린다 (카메라는 그대로)
        _uiState.value.searchMarkers?.let { submitSearch(it.query, fitCamera = false); return }
        // 재조회가 클러스터 결과를 확정하므로 진행 중인 카메라-이동 클러스터링은 취소.
        clusterJob?.cancel()
        // 진행 중인 이전 조회도 취소 → 필터 연타/줌 연속 변경 시 결과 역전 방지.
        // 아직 마커 모드에 들어가기 전인 검색 확정도 취소한다 — 늦게 끝나면 옛 필터로 마커 모드에 들어간다.
        fetchJob?.cancel()
        searchJob?.cancel()
        expandJob?.cancel()
        loadedCenterLat = lastCenterLat
        loadedCenterLng = lastCenterLng
        loadedZoom = lastZoom
        fetchJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            if (loadedZoom < AGGREGATE_ZOOM_BELOW) {
                fetchAggregated()
            } else {
                fetchExact()
            }
        }
    }

    /**
     * 조회 결과를 지금 줌으로 묶고, 무엇으로 묶었는지([clusteredPlaces], [clusteredZoom]) 기록한다.
     *
     * 묶는 동안(백그라운드) 카메라가 움직이면 [onCameraMove] 는 [lastZoom] 만 바꾸고 "조회 중"이라 재클러스터링을
     * 건너뛴다. 계산에 쓴 줌과 기록하는 줌이 같은 값이어야 한다 — 끝난 뒤의 lastZoom 을 기록하면 옛 줌 격자로 묶은
     * 결과가 "이미 이 줌으로 묶음"이 돼 다음 줌 변경까지 다시 묶이지 않았다. 그 사이 줌이 바뀌었으면 새 줌으로 다시 묶는다.
     */
    private suspend fun clusterAtCurrentZoom(shown: List<Place>): List<MapCluster> {
        var attempt = 0
        while (true) {
            val zoom = lastZoom
            val clusters = withContext(defaultDispatcher) { clusterPlaces(shown, zoom) }
            // 핀치가 계속되면 끝없이 따라가지 않는다 — 쓴 줌을 그대로 기록하므로 다음 카메라 이동이 다시 묶는다
            if (lastZoom == zoom || ++attempt >= MAX_RECLUSTER) {
                clusteredPlaces = shown
                clusteredZoom = zoom
                return clusters
            }
        }
    }

    /** 고줌(도시/거리) 경로: 뷰포트 내 개별 장소를 가져와 클라이언트에서 클러스터링. */
    private suspend fun fetchExact() {
        runCatching {
            repository.getPlacesInBounds(
                centerLat = loadedCenterLat,
                centerLng = loadedCenterLng,
                radiusKm = radiusForZoom(loadedZoom),
                categories = _uiState.value.selectedCategories,
                petFilters = _uiState.value.petFilters,
                myPetKg = _uiState.value.myPetKg,
                limit = EXACT_LIMIT,
            )
        }.onSuccess { loaded ->
            // 한도에 걸렸다면 이 뷰포트가 개별 조회로 감당할 밀도를 넘었다는 뜻이다.
            // DAO 가 중심 거리순으로 자르므로 그대로 그리면 화면 가장자리가 텅 비고
            // 클러스터 개수도 실제보다 작게 표시된다 → 전역을 실제 개수로 덮는 집계 경로로 전환.
            if (loaded.size >= EXACT_LIMIT) {
                Log.i(TAG, "exact rows hit limit($EXACT_LIMIT) at zoom $loadedZoom → aggregate")
                fetchAggregated()
                return@onSuccess
            }
            val shown = loaded.openNowFiltered()
            places = shown
            val clusters = clusterAtCurrentZoom(shown)
            _uiState.update {
                it.copy(isLoading = false, clusters = clusters, canResearch = false, isAggregated = false)
            }
            if (shown.isEmpty()) _events.send(MapEvent.NoResults)
        }.onFailure { e ->
            // 잡 취소(연속 카메라 이동·권한 허용 직후 재조회 등)는 실패가 아니다 —
            // runCatching 이 CancellationException 까지 잡으면 LoadFailed 가 오발된다.
            if (e is CancellationException) throw e
            Log.w(TAG, "getPlacesInBounds failed: ${e.message}")
            // 실패 시 "이 지역에서 다시 검색" 버튼을 다시 노출해 재시도 동선을 준다.
            _uiState.update { it.copy(isLoading = false, canResearch = true) }
            _events.send(MapEvent.LoadFailed)
        }
    }

    /**
     * 저줌(광역) 경로: SQL 그리드 집계로 셀별 개수만 가져온다.
     * 개별 로우 마샬링·클라이언트 클러스터링을 생략하고, 중심 근처 500개가 아니라
     * 화면 전역을 실제 개수 기반 클러스터로 고르게 덮는다.
     */
    /**
     * 저줌 집계 클러스터 탭: 셀 범위를 재조회해 실제 장소 목록으로 펼친다.
     * (집계 클러스터는 개별 좌표가 없어 지금까지는 줌인만 가능했다)
     */
    // 집계 셀 펼치기 잡. 새 펼치기·재조회(필터 변경)가 오면 취소한다 — 늦게 끝난 옛 요청이 옛 필터의
    // 목록 시트를 띄우거나, 셀을 연달아 탭했을 때 시트가 두 번 교체되지 않게.
    private var expandJob: Job? = null

    fun expandAggregatedCell(cell: GeoClusterCell) {
        expandJob?.cancel()
        expandJob = viewModelScope.launch {
            runCatching {
                repository.getPlacesInCell(
                    cell = cell,
                    categories = _uiState.value.selectedCategories,
                    petFilters = _uiState.value.petFilters,
                    myPetKg = _uiState.value.myPetKg,
                    // 호출부에서 개수가 적을 때만 펼치지만, 집계 이후 데이터가 달라졌을 때를 대비한 상한
                    limit = AGGREGATE_EXPAND_MAX + 1,
                )
            }.onSuccess { found ->
                val shown = found.openNowFiltered()
                _events.send(if (shown.isNotEmpty()) MapEvent.ExpandCluster(shown) else MapEvent.NoResults)
            }.onFailure { e ->
                if (e is CancellationException) throw e
                Log.w(TAG, "getPlacesInCell failed: ${e.message}")
                _events.send(MapEvent.LoadFailed)
            }
        }
    }

    private suspend fun fetchAggregated() {
        runCatching {
            repository.getClusterCells(
                centerLat = loadedCenterLat,
                centerLng = loadedCenterLng,
                radiusKm = radiusForZoom(loadedZoom),
                categories = _uiState.value.selectedCategories,
                petFilters = _uiState.value.petFilters,
                myPetKg = _uiState.value.myPetKg,
                gridDivisions = GRID_DIVISIONS,
                // 격자 수보다 작으면 어떤 셀이 버려지는지 정의되지 않아 지역이 통째로 비어 보인다.
                limit = GRID_DIVISIONS * GRID_DIVISIONS,
            )
        }.onSuccess { cells ->
            // 개별 좌표를 보유하지 않으므로 로컬 재클러스터링 대상(places)은 비운다.
            places = emptyList()
            val clusters = cells.map { cell ->
                MapCluster(
                    id = "cell_${cell.lat}_${cell.lng}",
                    lat = cell.lat,
                    lng = cell.lng,
                    members = emptyList(),
                    aggregatedCount = cell.count,
                    cell = cell,
                )
            }
            _uiState.update {
                it.copy(isLoading = false, clusters = clusters, canResearch = false, isAggregated = true)
            }
            if (cells.isEmpty()) _events.send(MapEvent.NoResults)
        }.onFailure { e ->
            if (e is CancellationException) throw e
            Log.w(TAG, "getClusterCells failed: ${e.message}")
            _uiState.update { it.copy(isLoading = false, canResearch = true) }
            _events.send(MapEvent.LoadFailed)
        }
    }

    companion object {
        private const val TAG = "MapViewModel"
        private const val KEY_CATEGORIES = "map_categories"
        private const val KEY_PET_FILTERS = "map_pet_filters"
        private const val KEY_OPEN_NOW = "map_open_now"
        private const val KEY_INITIAL_LOCATION_HANDLED = "map_initial_location_handled"
        private const val KEY_CAMERA = "map_camera" // [lat, lng, zoom]
        private const val KEY_SEARCH = "map_search" // 마커로 뿌려 둔 검색어
        private const val KEY_PREVIEW = "map_preview" // 미리보기 시트의 장소 id

        /**
         * 이 줌 미만에선 개별 로우 대신 SQL 그리드 집계로 개요를 그린다.
         *
         * 13 = 조회 반경 4km 경계. 실측(에셋 DB) 기준 서울·강남에서 반경 4km 는 약 620개인데
         * 반경 12km(줌 11~13)는 약 3,900개로 개별 조회 한도를 크게 넘는다. 넘는 구간을 개별
         * 조회로 처리하면 중심 거리순으로 잘려 화면 가장자리 마커가 사라지고 개수도 틀린다.
         */
        private const val AGGREGATE_ZOOM_BELOW = 13.0

        /**
         * 개별 로우 조회 상한. 실측 최대(반경 4km · 강남 약 620)의 3배 여유.
         * 클러스터링이 마커 수를 줄여주므로 병목은 마커가 아니라 로우 마샬링 비용이다.
         * 이 값에 걸리면 [fetchExact] 가 집계 경로로 폴백한다(데이터가 늘어나도 안전).
         */
        private const val EXACT_LIMIT = 2000

        /**
         * 뷰포트를 나눌 격자 분할 수(가로/세로). 집계 셀 = 클러스터 버블 하나.
         * 15 ≈ 1080px 화면을 [clusterPlaces] 와 같은 72px 셀로 나눈 값이라, 집계 경로와
         * 개별 경로의 클러스터 밀도가 시각적으로 비슷해진다. 더 키우면 버블끼리 겹친다.
         */
        private const val GRID_DIVISIONS = 15

        /**
         * 집계 클러스터를 탭했을 때 줌인 대신 목록으로 펼치는 개수 상한.
         * 이보다 많으면 목록이 과해 기존처럼 줌인한다. 시트 목록 높이(480dp)에 무리 없는 수준.
         */
        const val AGGREGATE_EXPAND_MAX = 30

        /** "지도에서 보기"로 특정 장소를 비출 때의 줌. */
        /** 묶는 사이 줌이 바뀌어 다시 묶는 횟수 상한 ([clusterAtCurrentZoom]) */
        private const val MAX_RECLUSTER = 3

        /** '영업 중' 결과를 이만큼 지나 다시 보면 새로 거른다 */
        const val OPEN_NOW_REFRESH_MS = 5 * 60_000L

        const val FOCUS_ZOOM = 16.0

        /**
         * 검색 확정 시 마커로 뿌리는 결과 상한. 목록 화면 상한(200)과 맞춘다 — 그 이상은 클러스터로
         * 뭉쳐도 한눈에 비교할 수 없고, 넘치면 pill 에 "이상"으로 알려 검색어를 좁히게 한다.
         */
        const val SEARCH_MARKERS_LIMIT = 200
    }
}
