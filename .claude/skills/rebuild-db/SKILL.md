---
name: rebuild-db
description: 공공데이터 CSV로 프리빌트 Room DB(app/src/main/assets/petmap.db)를 재생성한다. 반려동물 동반 장소 데이터셋이 갱신되어 앱 내장 DB를 새로 만들어야 할 때 사용.
---

# rebuild-db — 프리빌트 Room DB 재생성

앱은 `app/src/main/assets/petmap.db`를 Room `createFromAsset`으로 로드한다. 파싱/시딩이 없으므로
**DB 파일의 스키마·인덱스·`room_master_table`(identity_hash)·`user_version`이 앱의 Room 스키마와
정확히 일치해야** 첫 실행이 크래시 없이 로드된다. `tools/build_db.py`가 이를 재현한다.

## 데이터만 갱신할 때 (스키마 변경 없음)

`python3 tools/refresh_data.py --dry-run` 으로 바뀌는 내용을 보고, `python3 tools/refresh_data.py [--publish]` 로 반영한다.
아래 절차의 1(인허가·음식점 내려받기)·3(빌드)·4(verify_db·tools 테스트)를 순서대로 돌리고 지금 에셋과 비교한다
(변화 없으면 에셋 유지, 급감하면 중단). 기본 데이터셋은 `tools/data/pet.csv`·`act.csv`. 커밋·푸시·기기 확인은 직접 한다.
기준일은 생략하면 오늘이고, 그 날짜로 이미 게시했으면 스크립트가 날짜는 두고 판 번호(`meta.data_revision`)만 올린다(앱은 (기준일, 판 번호)가 더 클 때만 받는다). 판 번호를 모르는 구버전 앱(1.12 이하)은 날짜만 보므로 같은 날짜의 새 판은 기준일이 더 늦은 다음 게시 때 받는다 — 구버전에도 바로 보내려면 게시본보다 늦은 `--data-date` 를 직접 준다.
전화·운영시간이 한 카테고리에서 5% 넘게 비거나, 인허가 원본이 잘려 받아졌거나, 약국 운영시간 보강을 못 하면 멈춘다(`--force`).

## 재생성 절차

1. 새 CSV 확보 — [공공데이터포털](https://www.data.go.kr) "전국 반려동물 동반 가능 문화시설" (UTF-8).
   추가 데이터셋: "전국 문화 여가 활동 시설(액티비티)" (CP949, 인코딩 자동 판별됨).
   로그인 없이 받을 수 있다 (2026-09 기준 직접 다운로드 URL — 바뀌면 데이터셋 페이지 15111389 / 15111393 에서 다시 찾는다):
   ```bash
   curl -sL -A 'Mozilla/5.0' -o pet.csv 'https://www.data.go.kr/cmm/cmm/fileDownload.do?atchFileId=FILE_000000003214426&fileDetailSn=1'
   curl -sL -A 'Mozilla/5.0' -o act.csv 'https://www.data.go.kr/cmm/cmm/fileDownload.do?atchFileId=FILE_000000003000511&fileDetailSn=1'
   ```
   선택: 식약처 "반려동물 동반출입 음식점"(2026-03 제도, 약 2,700곳, 좌표 없음) →
   `python3 tools/fetch_restaurants.py` 가 다운로드·지오코딩해 `tools/data/restaurants.csv` 를 만든다
   (네이버 Geocoding Client Secret 또는 카카오 REST 키 필요, 좌표 캐시 `tools/data/geocode_cache.json` 재사용).
   이 파일은 **세 번째 인자**로 넘긴다(기본 데이터셋과 이름·150m 중복이면 기본 쪽이 유지된다).
   동물병원 보강: 지방행정 인허가 "동물병원"(전국 약 1만 건 중 영업/정상·좌표 있는 약 5,300곳) →
   `python3 tools/fetch_hospitals.py` 가 받아 `tools/data/hospitals.csv` 를 만든다(영업 중인데 좌표가 빈 곳은 주소를 지오코딩해 좌표를 채운다 — 음식점과 같은 캐시, 다른 시/군/구로 붙은 결과는 버림. 키가 없으면 캐시만 쓰고 캐시에 없는 주소가 남으면 멈춘다(`--allow-transient` 로 빼고 진행). 원본 좌표 EPSG:5174 를
   WGS84 로 변환 — `tools/test_fetch_hospitals.py`). 원본은 file.localdata.go.kr 이며 브라우저 UA·Referer 가 없으면 403.
   **네 번째 인자**로 넘긴다 — 기본 데이터셋과 겹치는 약 3,400곳은 이름·150m, 이름·도로명주소, 또는
   같은 건물(30m)·비슷한 이름(`same_building_dup`) 규칙으로 걸러지고 약 1,800곳이 새로 들어간다.
   동물약국 보강: 인허가 "동물용의약품 판매업"(영업/정상 약 13,700곳, 대부분 일반 약국이 함께 등록) →
   `python3 tools/fetch_hospitals.py --dataset=animal_pharmacies` → `tools/data/pharmacies.csv`, **마지막(다섯 번째) 인자**.
   약국 중복 규칙: 일반어("동물약국"·"온누리"·"약국"·"24시")를 뗀 이름이 같거나 뒷부분이 같으면(체인 접두어 "휴베이스"·"메디팜")
   30m 안 같은 곳, 앞부분 일치는 쓰지 않는다("반월당약국" ↔ "반월당경북약국"은 다른 곳). "○○동물약국" 등록명은 기존 약국
   10m 안이면 같은 곳. 2026-12 기준 약 6,100곳이 새로 들어간다(전체 약국 약 13,500곳).
   약국 운영시간: 인허가 원본에는 운영시간이 없다 → `python3 tools/fetch_pharmacy_hours.py` 가 국립중앙의료원
   "전국 약국 정보 조회 서비스"(공공데이터포털 인증키 `public.data.serviceKey`)로 `pharmacies.csv` 의 빈 운영시간·휴무일·전화번호를
   채운다(2026-12 기준 13,790곳 중 12,195곳 일치). `fetch_hospitals.py --dataset=animal_pharmacies` 뒤, `build_db.py` 앞에 실행.
   모든 입력 공통: 좌표가 150m 넘게 어긋나도 정규화 이름·도로명주소(쉼표·괄호 앞)가 같으면 같은 곳(`address_key`).
   폐업 정리: `python3 tools/fetch_closures.py` → `tools/data/closed.csv`(인허가 동물병원·동물약국 중 폐업·취소이고
   같은 이름의 영업 기록이 100m 안에 없는 곳). `build_db.py --closed=tools/data/closed.csv` 로 넘기면 같은 업종·이름·100m 안의
   장소를 뺀다(2026-10 기준 약 1,400곳). 휴업은 빼지 않는다.

2. **전달 경로를 고른다.**
   - **원격 게시(데이터만 바뀐 경우 권장)**: DB 버전은 그대로 두고 3~4단계 후 5단계(원격 게시)로 보낸다.
     기존 설치가 앱 업데이트 없이 하루 안에(Wi-Fi) 받는다. (기준일, 판 번호)가 지난 게시보다 **커야** 전달된다 — 같은 날 다시 낼 땐 `--data-revision` 을 올린다(구버전 앱 1.12 이하는 날짜만 보므로 `--data-date` 가 늦어야 받는다).
   - **앱 업데이트로 전달 / 스키마 변경**: 아래처럼 DB 버전을 올린다. 앱은 마이그레이션 없이 버전이 오르면 기존 파일을
     지우고 에셋을 재복사하므로, 버전을 그대로 두면 앱 업데이트만으로는 기존 설치가 새 데이터를 받지 못한다.
   - `PetMapDatabase.VERSION` +1, 직전 버전을 `RECREATED_FROM`에 추가
   - `tools/build_db.py`의 `DB_VERSION`을 같은 값으로
   - 엔티티가 바뀌지 않았으면 `identityHash`는 그대로다(버전은 해시에 포함되지 않음). 바뀌었으면 아래 절 참고.
   - 즐겨찾기는 `FavoriteBackup` 미러로 보존·복원되므로 별도 마이그레이션 코드는 필요 없다.

3. 스크립트 실행 (여러 CSV 가능 — **기본 데이터셋을 먼저** 줘야 중복 시 기본 메타가 우선):
   ```bash
   python3 tools/build_db.py --data-date=YYYY-MM-DD [--closed=tools/data/closed.csv] "<반려동물 CSV>" ["<액티비티 CSV>" ...]
   # --data-date: 공공데이터 기준일(설정 화면 "데이터 갱신일"). 생략 시 오늘
   # 출력 기본값: app/src/main/assets/petmap.db (마지막 인자가 .db 면 출력경로)
   # 성공 시: "✓ app/src/main/assets/petmap.db 생성: 고유 장소 N건, 기준일 ..., vN"
   ```
   - 원본에 동일 레코드가 대량 중복 → `이름+좌표` 기준으로 정제한다.
   - **장소 id 는 이전 DB 에서 물려받는다**(기본: 덮어쓸 출력 파일 = 지금 앱 에셋). 새 장소의 id 는 `이름_위도_경도` 원문이라
     상호 정제·지오코딩이 바뀌면 달라지는데, 같은 장소(id 동일 → 이름·150m → 이름·도로명주소 → 병원·약국 같은 건물)로
     판정되면 이전 id 를 쓴다. 즐겨찾기·최근 본 장소·공유 링크가 끊기지 않게 하려는 것 — 출력의 `id 물려받기` 줄에서
     "새 id" 가 실제 신규 장소 수와 비슷한지 확인한다. 다른 경로로 출력하면서 이전 DB 를 지정하려면
     `--previous=app/src/main/assets/petmap.db`, 끄려면 `--previous=none`.
   - **동반 가능 컬럼("반려동물 동반 가능정보"/"애완동물 출입 여부")이 Y 인 행만 수록**된다.
     이 컬럼이 없는 데이터셋(예: 캠핑)은 에러로 거부된다.
   - 카테고리 원문 → enum 매핑은 `category_name()`이 단일 소스다. CSV의 카테고리 컬럼 값이
     새로 등장하면 이 매핑을 갱신할 것.
   - 상호는 `clean_name()` 이 법인 표기를 떼고, `sortKey` 는 `sort_key()`(한글 0·영문 1·숫자 2 버킷 + 정규화 이름).
     목록 이름순은 이 컬럼으로 정렬한다 — 규칙 변경 시 `python3 -m unittest tools/test_build_db.py`.
   - 시/도 명칭은 `normalize_sido()`(SIDO_RENAMES) 가 현행 이름으로 맞춘다 — 지역 브라우징이 주소 첫 토큰으로 묶기 때문.
     새 데이터셋에서 다른 옛 표기가 나오면 여기에 추가.
   - `maxPetKg` 는 `parse_max_pet_kg()` 가 "입장 가능 동물 크기" 문구에서 뽑는다("10kg 미만" 9.99, "소형" 10, "중형" 25,
     "모두 가능"/"대형" 999, 판단 불가 NULL). 규칙을 바꾸면 `python3 -m unittest tools/test_build_db.py` 로 확인.
   - 실내/실외 여부는 Y/N → 1/0, 그 외·컬럼 없음 → **NULL(정보 없음)**. 앱은 NULL 을 "불가"가 아니라
     미표시/안내로 다룬다. 제한사항이 "야외만/실외만"이면 실내 0·실외 1 로 정규화한다.
   - FTS 색인(`places_fts`)은 스크립트가 함께 생성해 동봉한다. `fts_index()`는 앱의
     `PlaceFts.index()`(글자 단위 유니그램)와 반드시 동일해야 한다 — 어긋나면 검색이 조용히 0건이 된다.

4. 검증 — 계약 테스트(실기기/에뮬레이터)가 로드·개수·FTS 검색·meta 와 구버전 재생성을 확인한다:
   ```bash
   timeout 580 ./gradlew :app:connectedDebugAndroidTest \
     -Pandroid.testInstrumentationRunnerArguments.package=com.kimdev.petmap.data.local
   ```
   기기 없이 스키마 동기화만 빠르게 확인하려면 `python3 tools/verify_db.py` (최신 schemas JSON 대조).
   추가로 실제 앱을 설치해 첫 실행과 목록 검색을 확인:
   ```bash
   timeout 580 ./gradlew :app:assembleDebug
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   adb shell am start -n com.kimdev.petmap/.MainActivity
   adb logcat -d | grep -iE "FATAL|AndroidRuntime|Room|identity"
   ```

5. (원격 게시) GitHub Pages 리포에 올린다:
   ```bash
   python3 tools/publish_db.py ../kim2214.github.io    # 경로: kim2214/kim2214.github.io 로컬 체크아웃
   # → petmap/data/<identity_hash>/manifest.json + petmap-<기준일>.db.gz (직전 gz 는 CDN 캐시 대비로 한 번 더 남기고 그보다 오래된 것은 삭제)
   cd ../kim2214.github.io && git add petmap/data && git commit -m "펫맵 장소 데이터 <기준일>" && git push
   ```
   게시 확인: `curl -s https://kim2214.github.io/petmap/data/<identity_hash>/manifest.json`.
   앱은 설정 "새 데이터 확인"으로 바로 받을 수 있다. 바뀐 `assets/petmap.db` 도 앱 리포에 커밋해 새 설치가 같은 데이터로 시작하게 한다.
   스키마(identity_hash)가 바뀐 DB 는 새 디렉터리에 올라가므로 구버전 앱은 받지 않는다 — 그 앱을 배포한 뒤 게시한다.

## 스키마를 바꿨을 때 (중요)

엔티티(`PlaceEntity`/`FavoriteEntity`) 스키마를 바꾸면 `ROOM_IDENTITY_HASH`가 달라진다.
이때 `tools/build_db.py`가 만든 옛 DB는 로드 시 "Room cannot verify the data integrity"
크래시를 낸다. 절차:

1. `PetMapDatabase.VERSION` 을 올리고(`RECREATED_FROM` 에 직전 버전 추가) 빌드한다(`:app:compileDebugKotlin`).
   `exportSchema=true`라서 `app/schemas/com.kimdev.petmap.data.local.PetMapDatabase/<version>.json`이
   자동 갱신된다. 마이그레이션 클래스는 만들지 않는다 — 구버전은 에셋 재복사로 처리된다.
2. 그 JSON의 `"identityHash"` 값을 `tools/build_db.py`의 `ROOM_IDENTITY_HASH`에,
   새 version 을 `DB_VERSION`에 반영한다. DDL 이 바뀌었으면 `DDL` 목록도 schemas JSON 과 맞춘다.
3. 다시 `python3 tools/build_db.py`로 프리빌트 DB를 재생성한다.
4. `FavoriteEntity` 컬럼을 바꿨다면 `FavoriteBackup` 의 JSON 읽기/쓰기와 `readLegacyFavorites`(구버전 컬럼 폴백)도
   맞춘다 — 즐겨찾기가 살아남는 유일한 경로다.

## 로컬 검증용 sqlite 스니펫

```bash
cp app/src/main/assets/petmap.db test.db
sqlite3 test.db "PRAGMA user_version; SELECT COUNT(*) FROM places; SELECT COUNT(*) FROM places_fts;"
sqlite3 test.db "SELECT DISTINCT category FROM places LIMIT 12;"
```

에셋 DB는 FTS 테이블(`places_fts`)을 동봉한다 — `places` 와 행 수가 같아야 한다.
`meta` 테이블에 `data_date`(기준일)·`built_at`(생성일)이 있어야 한다. `data_revision`(같은 기준일 안의 판 번호)은 없으면 0 으로 본다.

## CSV 없이 버전/메타만 갱신할 때

원본 CSV 가 없고 스키마·버전만 바꿔야 하면(예: 엔티티 추가) 기존 에셋을 sqlite3 로 직접 손본다:
`CREATE TABLE`(schemas JSON 의 createSql 그대로) → `UPDATE room_master_table SET identity_hash=…` →
`PRAGMA user_version=N` → `VACUUM`. 끝나면 반드시 `python3 tools/verify_db.py` 로 대조한다.
