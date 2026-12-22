#!/usr/bin/env python3
"""
공공데이터 CSV → 프리빌트 Room DB(app/src/main/assets/petmap.db) 생성 스크립트.

앱이 Room(`createFromAsset`)으로 그대로 로드하므로, 스키마/인덱스/room_master_table
(identity_hash)/user_version 을 앱의 Room 스키마와 동일하게 맞춘다.

사용법:
    python3 tools/build_db.py [--data-date=YYYY-MM-DD] [--data-revision=N] [--closed=<폐업 CSV>] [--previous=<이전 DB>|none] "<CSV 경로>" ["<CSV 경로 2>" ...] [출력경로.db]
    # 마지막 인자가 .db 로 끝나면 출력경로, 아니면 전부 입력 CSV
    # 출력경로 기본값: app/src/main/assets/petmap.db
    # --data-date: 수록 데이터 기준일(설정 화면 "데이터 갱신일"에 표시). 생략 시 오늘 날짜
    # --data-revision: 같은 기준일 안에서 몇 번째 판인지(1부터, 생략 시 1). 같은 날 고쳐서 다시 게시할 때
    #                  날짜 대신 이 값을 올린다 — 앱은 (기준일, 판 번호)가 더 클 때만 받는다
    # --closed: tools/fetch_closures.py 가 만든 인허가 폐업 목록. 같은 업종·같은 이름·100m 안의 장소를 뺀다
    # --previous: 장소 id 를 물려받을 이전 DB. 생략하면 덮어쓸 출력 파일(지금 앱이 쓰는 DB)을 쓴다. none 이면 끈다

장소 id 안정화:
- 새 장소의 id 는 `이름_위도_경도` 원문으로 만든다. 그대로 두면 상호 정제 규칙·지오코딩·원본 좌표 표기가 바뀔 때마다
  id 가 달라져 즐겨찾기가 "데이터에서 빠진 장소"로 떨어지고, 공유 링크·최근 본 장소가 끊긴다.
- 그래서 이전 DB 에 같은 장소가 있으면 그 id 를 물려받는다(carry_forward_ids). 같은 장소 판정은 중복 제거 규칙과 같다:
  ① id 동일 ② 정규화 이름 같고 150m 안(가까운 것부터) ③ 정규화 이름·도로명주소 같음
  ④ 동물병원·약국은 같은 건물(30m)·비슷한 이름. 이전 id 하나는 한 장소에만 물려준다.

입력 CSV 규칙:
- 여러 파일을 주면 순서대로 합친다. 같은 장소(이름+좌표)는 먼저 온 파일이 우선.
- 인코딩은 UTF-8(-sig) → CP949 순으로 자동 판별한다.
- 반려동물 동반 가능 여부 컬럼("반려동물 동반 가능정보" 또는 "애완동물 출입 여부")이
  **반드시 있어야 하며, 값이 Y 인 행만 넣는다.** 컬럼이 없는 데이터셋(예: 캠핑)은
  동반 가능 여부를 판별할 수 없으므로 에러로 거부한다.
- 전화번호/홈페이지는 데이터셋별 컬럼명 차이를 흡수한다(시설 전화번호, 웹사이트).
- 실내/실외 여부("장소(실내) 여부"/"장소(실외)여부")는 Y→1, N→0, 그 외·컬럼 없음 → NULL(정보 없음).
  v5 까지는 NOT NULL 0 이라 컬럼이 없는 데이터셋(액티비티)이 "동반 불가"로 표시됐다.
  제한사항이 "야외만/실외만 동반 가능"이면 실내=0·실외=1 로 정규화한다(원본 34건이 실내 Y 로 모순).
- 시/도 명칭은 SIDO_RENAMES 로 현행 이름에 맞춘다(강원도 → 강원특별자치도, 전라북도 → 전북특별자치도,
  전라남도·광주광역시 → 전남광주통합특별시). 앱의 지역 브라우징이 주소 첫 토큰으로 시/도를 묶기 때문.
- 상호의 법인 표기("(주)", "주식회사" 등 앞/뒤)는 clean_name() 이 표시명에서 뗀다. sortKey 는 sort_key() —
  한글 → 영문 → 숫자 → 기타 버킷 뒤에 정규화 이름을 붙여 목록 이름순이 "(주)…"·숫자로 시작하지 않게 한다.
- maxPetKg: "입장 가능 동물 크기" 문구를 parse_max_pet_kg() 로 숫자화한다("10kg 미만" → 9.99, "소형" → 10,
  "모두 가능"/"대형" → 999, 판단 불가 → NULL). 앱의 "내 아이 가능" 필터가 SQL 로 비교한다.
- 식약처 "반려동물 동반출입 음식점" 목록은 tools/fetch_restaurants.py 가 지오코딩해 같은 컬럼 형식의
  CSV 로 만들어 준다. 좌표가 지오코딩 결과라 기본 데이터셋과 좌표가 조금 달라도 같은 가게일 수 있으므로,
  **정규화한 이름이 같고 150m 안**이면 중복으로 보고 먼저 온 파일을 유지한다.
- 지방행정 인허가 "동물병원"·"동물약국"은 tools/fetch_hospitals.py 가 같은 형식으로 만든다(마지막 입력들). 동물병원·약국은 추가로
  **같은 건물(30m) 안에서 일반어("24시"·"동물병원" 등)를 뺀 이름이 같거나 앞부분이 겹치면** 중복으로 본다
  (same_building_dup — 데이터셋 간 표기 차이 흡수).
- --closed: tools/fetch_closures.py 의 인허가 폐업 목록(동물병원·동물약국). 같은 업종·같은 이름·100m 안이면 뺀다.

버전 주의 (데이터 갱신 = 버전 업): 앱은 마이그레이션 없이 **DB 버전이 오르면 기존 파일을 지우고
에셋을 재복사**한다(PetMapDatabase.VERSION / RECREATED_FROM, 즐겨찾기는 미러로 보존·복원).
앱 업데이트로 장소 데이터를 기존 설치에 전달하려면 DB_VERSION 과 앱의 PetMapDatabase.VERSION 을
함께 올리고, 직전 버전을 RECREATED_FROM 에 추가해야 한다. 버전을 그대로 두면 신규 설치만 새 데이터를 받는다
(원격 게시 tools/publish_db.py 로 보낼 때는 버전을 올리지 않아도 된다).

FTS 주의: FTS 색인(places_fts)을 **동봉**한다. 색인을 여기서 만들어 두면 신규 설치가 첫 실행에
2.2만 행을 재색인하는 비용이 사라진다. fts_index() 는 앱의 PlaceFts.index()(글자 단위 유니그램)와
반드시 동일해야 한다. 어긋나면 검색이 조용히 빈 결과를 반환한다 (androidTest 의 PetMapDatabaseAssetTest 가 검증).

meta 테이블: data_date(기준일)·built_at(생성일)을 기록한다. 앱은 data_date 를 설정 화면에 표시한다
(MetaEntity.KEY_DATA_DATE 와 키 이름이 같아야 함).

identity_hash 주의: 엔티티(PlaceEntity/FavoriteEntity) 스키마가 바뀌면 ROOM_IDENTITY_HASH 도
바뀐다. 기준값은 app/schemas/com.kimdev.petmap.data.local.PetMapDatabase/<version>.json 의
"identityHash" (exportSchema=true 로 빌드 시 자동 갱신됨). 동기화가 어긋나면
androidTest 의 PetMapDatabaseAssetTest 가 실패한다.
"""
import csv
import difflib
import datetime
import math
import os
import re
import sqlite3
import statistics
import sys

ROOM_IDENTITY_HASH = "f73e8da48ecee6b464710547abbab63e"  # app/schemas/**/<DB_VERSION>.json 의 identityHash (현재 10.json)
DB_VERSION = 10  # v10: 동물병원 인허가(LOCALDATA) 보강. v9: sortKey(이름순 정렬 키) + 법인 표기 제거. v8: 시/도 정규화. v7: maxPetKg. v6: 실내/실외 nullable. 앱 PetMapDatabase.VERSION 과 동일

# 앱이 읽는 meta 키 (MetaEntity.KEY_DATA_DATE)
META_KEY_DATA_DATE = "data_date"
# 같은 기준일 안에서의 판 번호 (MetaEntity.KEY_DATA_REVISION). 이 키가 없는 옛 DB 는 0 으로 본다
META_KEY_DATA_REVISION = "data_revision"

DDL = [
    "CREATE TABLE android_metadata (locale TEXT)",
    "CREATE TABLE room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)",
    "CREATE TABLE `favorites` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `category` TEXT NOT NULL, "
    "`roadAddress` TEXT NOT NULL, `lat` REAL NOT NULL, `lng` REAL NOT NULL, `phone` TEXT, "
    "`memo` TEXT, `addedAt` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
    "CREATE TABLE `places` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `category` TEXT NOT NULL, "
    "`roadAddress` TEXT NOT NULL, `lotAddress` TEXT NOT NULL, `lat` REAL NOT NULL, `lng` REAL NOT NULL, "
    "`phone` TEXT, `operatingTime` TEXT, `closedDays` TEXT, `homepage` TEXT, `allowedPetSize` TEXT, "
    "`restriction` TEXT, `indoorAllowed` INTEGER, `outdoorAllowed` INTEGER, "
    "`parkingAvailable` INTEGER, `fee` TEXT, `petFee` TEXT, `description` TEXT, `maxPetKg` REAL, `sortKey` TEXT NOT NULL, PRIMARY KEY(`id`))",
    "CREATE INDEX `index_places_lat_lng` ON `places` (`lat`, `lng`)",
    "CREATE INDEX `index_places_category` ON `places` (`category`)",
    "CREATE INDEX `index_places_sortKey` ON `places` (`sortKey`)",
    "CREATE TABLE `meta` (`key` TEXT NOT NULL, `value` TEXT NOT NULL, PRIMARY KEY(`key`))",
]

BLANK = {"", "정보없음", "해당없음", "없음", "-"}


def meaningful(s):
    s = (s or "").strip()
    return None if s in BLANK else s


# 액티비티 데이터셋(레저/체육/공원)의 카테고리3 값들 → SPORTS
def clean_phone(phone):
    """자리 채움 번호("031-000-0000", "02-0000-0004")는 없는 번호다 — 비운다. 그 외에는 그대로."""
    if not phone:
        return phone
    d = re.sub(r"\D", "", phone)
    if not d.startswith("0"):
        return phone
    prefix = 2 if d.startswith("02") else 4 if d.startswith("050") else 3
    exchange = d[prefix:-4]
    if len(d) - prefix >= 6 and set(exchange) <= {"0"}:
        return None
    # 지역번호(02, 031~064) 뒤의 국번은 0 으로 시작하지 않는다 — "02087032720", "054-054-0054"(지역번호를 두 번 적음)
    # 같은 값은 걸 수 없는 번호다. 070·050·010 은 이 규칙 밖이다.
    if len(d) >= 9 and re.match(r"0(?:2|[3-6]\d)$", d[:prefix]) and d[prefix:prefix + 1] == "0":
        return None
    return phone


_HOST_RE = re.compile(r"(?:https?://)?[\w-]+(?:\.[\w-]+)+")  # 한글 도메인도 주소다
# 문구에 묻힌 주소. 앞이 "@"·글자면 주소의 시작이 아니다("인스타그램 @abc.def" 의 abc.def 는 계정 이름)
_ASCII_HOST_RE = re.compile(r"(?<![\w@.-])(?:https?://)?[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+[^\s)]*")
_NEXT_VALUE_RE = re.compile(r",\s+|\s+(?=https?:?//)")   # 값 여럿: "a.com, b.com" · "http://a http://b"
_URL_PIECE_RE = re.compile(r"[!-~]+")                     # 공백으로 끊긴 주소의 나머지 조각(영문·기호만)
_HOST_COMMA_RE = re.compile(r"^((?:https?://)?[A-Za-z0-9.-]+),(?=[A-Za-z0-9-]+(?:[./]|$))")


_EMAIL_RE = re.compile(r"(?:https?://)?[\w.+-]+@[\w-]+(?:\.[\w-]+)+")


def clean_homepage(url):
    """홈페이지 칸의 깨진 값 정리: 주소가 여럿이면 첫 주소만, 주소 안에 낀 공백·끝의 쉼표는 떼고, 스킴 오타("http//")와
    호스트의 쉼표 오타("www,a.com")를 고친다. 주소 뒤에 붙은 안내("… (네이버)", "…, 예약: 010-…")는 뗀다.
    주소가 아닌 값("about:blank#blocked", 점 없는 호스트, 안내 문구, 계정 이름)은 비운다. 판단이 안 서면 그대로 둔다.

    쉼표는 뒤에 공백이 있을 때만 값의 경계로 본다 — 주소 안의 쉼표("…?VdkVgwKey=15,00470000,33")는 그대로 둔다.
    """
    if not url:
        return url
    text = url.strip()
    pieces = _NEXT_VALUE_RE.split(text)[0].split()
    if not pieces:
        return None
    joined = pieces[0]
    for piece in pieces[1:]:  # "http://www.pusan po.or.kr" 는 잇고, "https://a.com/1 (네이버)"·"a.com 문의" 는 끊는다
        if "(" in piece or not _URL_PIECE_RE.fullmatch(piece):
            break
        joined += piece
    joined = joined.rstrip(",.")
    joined = re.sub(r"^(https?)(?::/*|//)", r"\1://", joined)
    joined = _HOST_COMMA_RE.sub(r"\1.", joined)
    if joined.startswith("about:"):
        return None
    if _EMAIL_RE.fullmatch(joined):  # "http://someone@naver.com" — 메일 주소를 적은 것 ("band.us/@name" 은 주소다)
        return None
    host = re.sub(r"^https?://", "", joined).split("/", 1)[0]
    if "?" in host.split(".", 1)[0]:  # "caf?.naver.com" — 호스트 이름의 글자가 깨졌다
        return None
    if "." in joined and (_HOST_RE.match(joined) or not re.search(r"[\s(]", text)):
        return joined
    found = _ASCII_HOST_RE.search(text)  # "낙동강체육공원 (gumisports.or.kr)"
    return found.group(0) if found else None


SPORTS_HINTS = (
    "골프", "탁구", "테니스", "낚시", "볼링", "풋살", "농구", "야구", "클라이밍",
    "배드민턴", "스케이트", "수상스키", "유람선", "래프팅", "패러글라이딩",
    "서바이벌", "사격", "방탈출", "레일바이크", "VR", "당구", "수영",
)


def category_name(raw, raw_group=""):
    """카테고리3(+보조로 카테고리1) → PlaceCategory enum name 매핑."""
    r = (raw or "").strip()
    exact = {
        "동물병원": "HOSPITAL", "동물약국": "PHARMACY", "반려동물용품": "SHOP", "미용": "GROOMING",
        "카페": "CAFE", "식당": "RESTAURANT", "제과점": "CAFE", "펜션": "ACCOMMODATION", "호텔": "ACCOMMODATION",
        "박물관": "CULTURE", "미술관": "CULTURE", "문예회관": "CULTURE", "여행지": "TRAVEL", "위탁관리": "CARE",
    }
    if r in exact:
        return exact[r]
    if not r:
        return "ETC"
    if "병원" in r: return "HOSPITAL"
    if "약국" in r: return "PHARMACY"
    if "용품" in r: return "SHOP"
    if "미용" in r: return "GROOMING"
    if "카페" in r or "제과" in r or "베이커리" in r: return "CAFE"
    if "식당" in r or "음식" in r: return "RESTAURANT"
    if "펜션" in r or "호텔" in r or "숙박" in r: return "ACCOMMODATION"
    if "박물" in r or "미술" in r or "문예" in r: return "CULTURE"
    if "여행" in r: return "TRAVEL"
    if any(k in r for k in SPORTS_HINTS): return "SPORTS"
    g = (raw_group or "").strip()
    if "레저" in g or "체육" in g: return "SPORTS"
    return "ETC"


def fts_index(field):
    """앱 PlaceFts.index() 와 동일: isalnum 글자(L*·Nd·Nl·No) 유니그램을 공백으로 분리, 소문자화.
    규칙을 바꾸면 tools/fts_golden.json 과 두 쪽 테스트(test_build_db·PlaceFtsTest)를 함께 고친다."""
    if not field:
        return ""
    return " ".join(ch.lower() for ch in field if ch.isalnum())


def build_fts(db):
    """places 전체로 places_fts(FTS4) 색인을 생성한다. DDL 은 앱 PlaceFts.create() 와 동일."""
    db.execute("CREATE VIRTUAL TABLE places_fts USING fts4(name, roadAddress)")
    rows = db.execute("SELECT rowid, name, roadAddress FROM places").fetchall()
    db.executemany(
        "INSERT INTO places_fts(docid, name, roadAddress) VALUES (?,?,?)",
        ((rid, fts_index(name), fts_index(road)) for rid, name, road in rows),
    )


# "내 반려견" 필터용: 입장 가능 동물 크기 문구 → 최대 체중(kg). 앱 PetInfo.NO_LIMIT_KG 와 동일
NO_LIMIT_KG = 999.0
SMALL_KG = 10.0   # 소형견 상한 (통상 10kg 미만)
MEDIUM_KG = 25.0  # 중형견 상한 (통상 10~25kg)
_KG_RE = re.compile(r"(\d+(?:\.\d+)?)\s*kg", re.IGNORECASE)


def parse_max_pet_kg(text):
    """
    '입장 가능 동물 크기' 문구를 최대 체중(kg) 하나로 정규화한다. 판단이 안 서면 None(정보 없음 → 필터 제외).
    - "모두 가능" 포함 → 999 (다른 동물 종이 덧붙어 있어도)
    - "N kg 미만" → N-0.01, "N kg 이하/이내/까지"·단서 없음 → N. 숫자가 여럿(주말/평일)이면 가장 작은 값(보수적)
    - "이상"·범위("6~18kg")·"고양이"만·특수동물 등 개 크기를 뜻하지 않는 문구 → None
    - kg 없이 "대형" → 999, "중형" → 25, "소형" → 10
    """
    t = (text or "").strip()
    if not t:
        return None
    if "모두 가능" in t:
        return NO_LIMIT_KG
    if "이상" in t or re.search(r"\d\s*[~\-]\s*\d", t):
        return None
    nums = [float(m) for m in _KG_RE.findall(t)]
    if nums:
        kg = min(nums)
        return round(kg - 0.01, 2) if "미만" in t else kg
    if "대형" in t:
        return NO_LIMIT_KG
    if "중형" in t:
        return MEDIUM_KG
    if "소형" in t:
        return SMALL_KG
    return None


# 상호 앞뒤의 법인 표기. 표시명에서 떼고(가독성), 정렬 키에서도 제외한다("(주) 세녹코리아"가 맨 위로 몰리지 않게).
_CORP_RE = re.compile(r"^(?:\(주\)|㈜|\(유\)|\(사\)|\(재\)|주식회사|유한회사|사단법인|재단법인)\s*|\s*(?:\(주\)|㈜|\(유\)|주식회사|유한회사)$")


def clean_name(name):
    """상호에서 법인 표기(앞/뒤)를 제거한다. 결과가 비면 원문 유지."""
    # 원본의 줄 맞춤 공백("명휘동물병원             *출장진료전문병원")도 한 칸으로 줄인다
    n = re.sub(r"\s+", " ", name or "").strip()
    cleaned = _CORP_RE.sub("", n).strip()
    return cleaned or n


def usable_name(name, category):
    """이름으로 쓸 수 있는 값인지. 글자·숫자가 하나도 없는 값("-")은 이름이 아니다.
    인허가에서 오는 병원·약국은 한 글자 이름("서")도 잘린 등록명으로 보고 뺀다(다른 업종의 한 글자 상호는 실재한다)."""
    letters = re.sub(r"[^0-9A-Za-z가-힣一-鿿]", "", name or "")
    return len(letters) >= (2 if category in SAME_BUILDING_CATEGORIES else 1)


# 반려동물을 데려갈 수 있는 병원이 아닌 곳: 진료실 없이 농가를 도는 출장진료 전문(등록 주소는 사무실·자택),
# 축협·양돈·낙농 조합 부설, 양계·수산 같은 산업동물 전문. 이름에 그 표지가 분명한 곳만 뺀다 —
# "○○가축병원"은 시골에서 반려동물도 보는 곳이 섞여 있어 남긴다. "현대동물병원"(…대동물…)·"한우리동물병원"처럼
# 글자만 겹치는 이름을 잡지 않도록 낱말을 고른다.
_LIVESTOCK_RE = re.compile(
    r"출장|산업동물|축협|축산|농협|협동조합|양돈|낙농|양계|가금|양봉|피그|수산동물|수산질병|목장|가축약품|한우(?!리)")


def livestock_only(name, category):
    """산업동물·출장진료 전문 동물병원인지 (반려동물 동반 장소로 싣지 않는다)"""
    return category == "HOSPITAL" and bool(_LIVESTOCK_RE.search(re.sub(r"\s+", "", name or "")))


def sort_key(name):
    """
    이름순 정렬 키: [버킷][정규화 이름]. 버킷은 한글 0 → 영문 1 → 숫자 2 → 기타 3 (한국 사용자가 한글 상호를 먼저 기대).
    법인 표기·앞쪽 기호를 떼고 소문자화한다. SQLite BINARY 정렬(UTF-8 바이트) 기준으로 같은 버킷 안에서는 가나다/abc 순.
    """
    n = clean_name(name).lower()
    n = re.sub(r"^[^0-9a-z가-힣]+", "", n) or n
    ch = n[:1]
    bucket = "0" if "가" <= ch <= "힣" else "1" if ch.isascii() and ch.isalpha() else "2" if ch.isdigit() else "3"
    return bucket + n


# 시/도 명칭 정규화: 원본(2022~2025 작성)은 옛 이름, 지오코더(2026)는 현행 이름을 쓴다.
# 지역 브라우징이 주소 앞 토큰으로 시/도를 묶으므로 한 가지 표기로 맞춘다(현행 공식 명칭 기준).
SIDO_RENAMES = {
    "강원도": "강원특별자치도",
    "전라북도": "전북특별자치도",
    "전라남도": "전남광주통합특별시",
    "광주광역시": "전남광주통합특별시",
}


def normalize_sido(address):
    """주소 첫 토큰(시/도)이 옛 이름이면 현행 이름으로 바꾼다. 그 외는 그대로."""
    a = (address or "").strip()
    if not a:
        return a
    head, sep, rest = a.partition(" ")
    new = SIDO_RENAMES.get(head)
    return f"{new}{sep}{rest}" if new else a


# --- 시/군/구 개편 -----------------------------------------------------------
# 2026년 개편으로 구가 나뉘거나 새로 생긴 곳. 기본 데이터셋은 옛 이름, 인허가·지오코더는 새 이름이라 같은 건물이
# 두 구로 갈려 지역 브라우징이 쪼개지고 이름·주소 중복 판정도 빗나간다. 도로명만으로는 새 구를 알 수 없으므로,
# 새 이름이 붙은 주소에서 "법정동(읍·면) → 새 구"를 배워 옛 이름 주소에 적용한다(DistrictModernizer).
# (시/도, 옛 시/군/구) → 나뉜 새 구. 옛 구 이름이 새 구로 바뀐다.
SPLIT_DISTRICTS = {
    ("인천광역시", "서구"): ("서해구", "검단구"),
    ("인천광역시", "중구"): ("영종구", "제물포구"),
    ("인천광역시", "동구"): ("제물포구",),
}
# (시/도, 시) → 새로 생긴 일반구. 시 이름 뒤에 구가 끼어든다("화성시 동탄대로" → "화성시 동탄구 동탄대로").
NEW_CITY_DISTRICTS = {("경기도", "화성시"): ("만세구", "효행구", "병점구", "동탄구")}
_DONG = re.compile(r".+(동|읍|면|리|가)$")
_PAREN_DONG = re.compile(r"\(([^,)\s]+동)")


def _district_of(address):
    """주소 → (개편 지역 키, 지금 붙어 있는 새 구 | None, 후보 새 구들, 동이 올 토큰 위치). 개편과 무관하면 None."""
    t = (address or "").split()
    if len(t) < 2:
        return None
    for (sido, old), new in SPLIT_DISTRICTS.items():
        if t[0] == sido and t[1] == old:
            return (sido, old), None, new, 2
        if t[0] == sido and t[1] in new:
            # 새 구가 어느 옛 구에서 왔는지: 제물포구는 중구·동구 양쪽에서 온다 → 배울 때는 후보에 든 모든 옛 구에 넣는다
            return (sido, None), t[1], new, 2
    for (sido, city), new in NEW_CITY_DISTRICTS.items():
        if t[0] == sido and t[1] == city:
            if len(t) > 2 and t[2] in new:
                return (sido, city), t[2], new, 3
            return (sido, city), None, new, 2
    return None


def _dong_of(road, lot):
    """법정동·읍·면 이름. 지번주소의 동이 가장 믿을 만하고, 없으면 도로명주소의 읍·면이나 괄호 속 동."""
    for address in (lot, road):
        info = _district_of(address)
        t = (address or "").split()
        if info and len(t) > info[3] and _DONG.match(t[info[3]]):
            return t[info[3]]
    m = _PAREN_DONG.search(road or "")
    return m.group(1) if m else None


class DistrictModernizer:
    """옛 구 이름 주소를 새 구 이름으로 바꾼다. learn() 으로 전체 입력을 먼저 훑은 뒤 apply() 한다."""

    NEIGHBOURS = 3
    MAX_NEIGHBOUR_METERS = 5000.0
    MIN_SHARE = 0.9

    def __init__(self):
        self.votes = {}   # (시/도, 동) -> {새 구: 건수}
        self.points = []  # (lat, lng, 시/도, 새 구) — 동으로 못 정할 때 가까운 곳을 본다
        self.stats = {"dong": 0, "single": 0, "near": 0, "unknown": 0}

    def learn(self, road, lot, lat, lng):
        for address in (road, lot):
            info = _district_of(address)
            if info and info[1]:
                sido, gu = info[0][0], info[1]
                dong = _dong_of(road, lot)
                if dong:
                    by_gu = self.votes.setdefault((sido, dong), {})
                    by_gu[gu] = by_gu.get(gu, 0) + 1
                if lat is not None:
                    self.points.append((lat, lng, sido, gu))
                return

    def _resolve(self, sido, candidates, dong, lat, lng):
        if len(candidates) == 1:
            return candidates[0], "single"
        by_gu = {g: n for g, n in self.votes.get((sido, dong), {}).items() if g in candidates}
        if by_gu:
            gu, n = max(by_gu.items(), key=lambda kv: kv[1])
            if n / sum(by_gu.values()) >= self.MIN_SHARE:
                return gu, "dong"
        if lat is not None:
            nearest = sorted(
                ((lat - la) ** 2 + ((lng - ln) * 0.8) ** 2, g)
                for la, ln, s, g in self.points if s == sido and g in candidates
            )[:self.NEIGHBOURS]
            limit = (self.MAX_NEIGHBOUR_METERS / 111_000) ** 2
            if nearest and nearest[0][0] <= limit and len({g for _, g in nearest}) == 1:
                return nearest[0][1], "near"
        return None, "unknown"

    def apply(self, road, lot, lat, lng):
        """(도로명주소, 지번주소) → 새 구 이름을 넣은 (도로명주소, 지번주소). 정할 수 없으면 그대로."""
        infos = [d for d in (_district_of(road), _district_of(lot)) if d]
        old = [d for d in infos if d[1] is None]
        if not old:
            return road, lot  # 개편 지역이 아니거나 이미 새 이름
        labelled = next((d[1] for d in infos if d[1]), None)
        if labelled:
            gu, how = labelled, "dong"  # 한쪽 주소에 이미 새 구가 적혀 있다
        else:
            gu, how = self._resolve(old[0][0][0], old[0][2], _dong_of(road, lot), lat, lng)
        self.stats[how] += 1
        if gu is None:
            return road, lot
        return self._rename(road, gu), self._rename(lot, gu)

    @staticmethod
    def _rename(address, gu):
        info = _district_of(address)
        if not info or info[1]:
            return address
        tokens = address.split()
        if info[0] in SPLIT_DISTRICTS:
            tokens[1] = gu          # 옛 구 이름을 새 구로
        else:
            tokens.insert(2, gu)    # 시 뒤에 새 구를 끼운다
        return " ".join(tokens)


def yn(value):
    """Y/N → 1/0, 그 외(빈칸·컬럼 없음) → None(정보 없음)."""
    return {"Y": 1, "N": 0}.get((value or "").strip())


OUTDOOR_ONLY_HINTS = ("야외만", "실외만")


def normalize_name(name):
    """중복 판정용 이름: 공백·괄호 내용·법인 표기·기호 제거, 소문자."""
    n = re.sub(r"\(.*?\)", "", name)
    n = re.sub(r"\(주\)|㈜|주식회사", "", n)
    n = re.sub(r"[^0-9A-Za-z가-힣]", "", n)
    return n.lower()


def near(lat1, lng1, lat2, lng2, meters=150.0):
    """대략적 평면 거리(한반도 위도에서 충분)."""
    dlat = (lat1 - lat2) * 111_000.0
    dlng = (lng1 - lng2) * 111_000.0 * math.cos(math.radians(lat1))
    return math.hypot(dlat, dlng) <= meters


# 같은 건물(30m) 안의 동물병원은 이름 표기가 달라도 같은 곳일 가능성이 높다 — 인허가 데이터(fetch_hospitals.py)와
# 기본 데이터셋의 표기 차이("웰니스클리닉(청계천점)" ↔ "웰니스클리닉 청계천점", "24시 루시드 동물메디컬센터" ↔
# "루시드 동물메디컬센터")를 흡수한다. 다른 업종은 같은 건물에 다른 가게가 흔해("롯데마트 X점" ↔ "다이소 롯데마트X점")
# 적용하지 않는다.
SAME_BUILDING_METERS = 30.0
# 동물약국도 인허가 데이터(fetch_hospitals.py --dataset=animal_pharmacies)와 표기가 갈린다("온누리약국" ↔ "온누리동물약국").
SAME_BUILDING_CATEGORIES = ("HOSPITAL", "PHARMACY")
# 같은 업종·같은 전화번호가 이 거리 안에 다른 이름으로 또 나오면 상호가 바뀐 같은 곳으로 본다
SAME_PHONE_METERS = 50.0
# 같은 업종·같은 전화번호에 이름까지 서로의 변형(name_variant)이면 더 멀어도 같은 곳이다 — 데이터셋마다 좌표가
# 수십~수백 m 어긋난다("별담은온누리약국" ↔ "별담은약국" 86m, 같은 도로명주소). 상호 변경 규칙과 마찬가지로 앞 파일의
# 장소와만 견주고, 그 이름이 이 파일에도 따로 살아 있으면(같은 건물의 두 사업자) 묶지 않는다.
SAME_PHONE_VARIANT_METERS = 300.0


def name_variant(name_a, name_b, category="HOSPITAL"):
    """두 이름이 서로의 변형(표기·지점명·체인명 차이)인지. 업종 일반어를 뗀 이름으로 본다:
    한쪽이 다른 쪽에 통째로 들어 있거나("참" ⊂ "3층엔참", "센트럴" ⊂ "vi센트럴"), 2글자 이상 겹치고 그 길이가
    짧은 쪽의 절반 이상이면 변형. "성남다온" ↔ "래온", "코끼리" ↔ "아빠와", "키다리" ↔ "송" 은 아니다."""
    def loose(name):
        n = re.sub(r"[^0-9A-Za-z가-힣]", "", name).lower()
        for w in GENERIC_NAME_WORDS.get(category, ()):
            n = n.replace(w, "")
        return n

    a, b = loose(name_a), loose(name_b)
    if not a or not b:
        return False
    short, long_ = sorted((a, b), key=len)
    if short in long_:
        return True
    m = difflib.SequenceMatcher(None, a, b, autojunk=False).find_longest_match(0, len(a), 0, len(b))
    return m.size >= 2 and m.size * 2 >= len(short)


def phone_key(phone):
    """같은 번호 판정용 숫자열. 지역번호부터 적힌 번호만 쓴다 — 1588 같은 대표번호는 여러 지점이 함께 쓴다."""
    digits = re.sub(r"\D", "", phone or "")
    return digits if len(digits) >= 9 and digits[0] == "0" else ""
GENERIC_NAME_WORDS = {
    "HOSPITAL": ("24시", "동물메디컬센터", "동물의료센터", "동물병원", "메디컬센터", "의료센터"),
    # "온누리"는 체인 표기("조은온누리약국" ↔ "조은약국")
    "PHARMACY": ("24시", "동물약국", "온누리", "약국"),
}


def core_name(name, category="HOSPITAL"):
    """느슨한 중복 판정용 이름: 괄호를 떼지 않은 정규화 + 업종 일반어 제거 (2글자 미만이면 빈 값)."""
    n = re.sub(r"\(주\)|㈜|주식회사", "", name)
    n = re.sub(r"[^0-9A-Za-z가-힣]", "", n).lower()
    for w in GENERIC_NAME_WORDS.get(category, ()):
        n = n.replace(w, "")
    return n if len(n) >= 2 else ""


def same_building_dup(core_a, core_b, category="HOSPITAL"):
    """핵심 이름이 같거나, 짧은 쪽(3글자 이상)이 긴 쪽의 앞부분이면 같은 곳 (지점명·24시 표기 차이 흡수).
    포함이 아니라 앞부분만 보는 이유: "신도림" ↔ "아이러브펫신도림점", "대구" ↔ "대구야간응급연합"처럼
    지명만 겹치는 다른 병원을 묶지 않기 위해서다.
    약국은 체인 접두어("휴베이스 안녕약국" ↔ "안녕약국", "메디팜빛고을약국" ↔ "빛고을약국")가 앞에 붙으므로
    뒷부분 일치도 같은 곳으로 보고, 일반어를 뗀 이름이 짧아("건강", "용봉") 뒷부분은 2글자부터 인정한다.
    앞부분 일치는 약국엔 쓰지 않는다 — "반월당약국" ↔ "반월당경북약국"처럼 동네 이름으로 시작하는 다른 약국이
    같은 건물(역사·상가)에 흔하다."""
    if not core_a or not core_b:
        return False
    if core_a == core_b:
        return True
    short, long_ = sorted((core_a, core_b), key=len)
    if category == "PHARMACY":
        return len(short) >= 2 and long_.endswith(short)
    return len(short) >= 3 and long_.startswith(short)


# 인허가 동물약국 중 "부평동물약국"처럼 상호 대신 '○○동물약국'으로 등록된 곳이 기존 약국 바로 옆(10m)에 있으면
# 같은 약국의 등록명으로 본다. 거리만으로 묶지 않는 이유: 병원 앞 같은 건물에 약국 여러 곳이 나란히 있는 일이 흔하다.
PHARMACY_ALIAS_METERS = 10.0


def pharmacy_alias_dup(name):
    """상호가 '○○동물약국' 형태인지 (기존 약국 10m 안이면 같은 곳으로 본다)"""
    return "동물약국" in name.replace(" ", "")


def address_key(road):
    """같은 곳 판정용 도로명주소: 쉼표·괄호 뒤 상세(층·호·동명)를 떼고 공백 정리 + 시/도 현행화."""
    base = re.split(r"[,(]", road or "")[0]
    return normalize_sido(re.sub(r"\s+", " ", base).strip())


def grid_cell(lat, lng):
    """약 100m 격자 (30m 이웃 탐색용)."""
    return int(math.floor(lat * 1000)), int(math.floor(lng * 1000))



def carry_forward_ids(current, previous):
    """
    이전 DB 의 장소 id 를 같은 장소에 물려준다 (장소 id 안정화 — 모듈 설명 참고).

    current / previous: [{"id", "name", "category", "road", "lat", "lng"}] (road 는 normalize_sido 적용된 도로명주소)
    반환: ({current id: 최종 id}, {"exact", "near", "address", "building", "new"} 건수)
    단계마다 아직 짝이 없는 것끼리만 맞춘다 — 앞 단계(더 확실한 판정)가 우선이고, 이전 id 는 한 번만 쓴다.
    짝이 없는 새 장소는 자기 id 를 쓰되, 그 id 를 다른 장소가 이미 물려받았으면 접미사(~2, ~3…)로 피한다.
    """
    final = {}
    claimed = set()
    stats = {"exact": 0, "near": 0, "address": 0, "building": 0, "new": 0}
    prev_ids = {p["id"] for p in previous}

    def take(cur, prev_id, kind):
        final[cur["id"]] = prev_id
        claimed.add(prev_id)
        stats[kind] += 1

    # ① id 동일
    for c in current:
        if c["id"] in prev_ids:
            take(c, c["id"], "exact")

    def pending():
        return [c for c in current if c["id"] not in final]

    def free_prev():
        return [p for p in previous if p["id"] not in claimed]

    # ② 정규화 이름 같고 150m 안 — 후보 쌍을 거리순으로 짝짓는다(가장 가까운 것끼리 먼저)
    by_key = {}
    for p in free_prev():
        k = normalize_name(p["name"])
        if k:
            by_key.setdefault(k, []).append(p)
    pairs = []
    for c in pending():
        for p in by_key.get(normalize_name(c["name"]), ()):
            if near(c["lat"], c["lng"], p["lat"], p["lng"]):
                d = (c["lat"] - p["lat"]) ** 2 + ((c["lng"] - p["lng"]) * math.cos(math.radians(c["lat"]))) ** 2
                pairs.append((d, c["id"], p["id"]))
    cur_by_id = {c["id"]: c for c in current}
    for _, cid, pid in sorted(pairs):
        if cid not in final and pid not in claimed:
            take(cur_by_id[cid], pid, "near")

    # ③ 정규화 이름 + 도로명주소 (데이터셋·지오코딩 차이로 좌표가 150m 넘게 어긋난 경우)
    by_name_addr = {}
    for p in free_prev():
        k, a = normalize_name(p["name"]), address_key(p["road"])
        if k and a:
            by_name_addr.setdefault((k, a), []).append(p)
    for c in pending():
        for p in by_name_addr.get((normalize_name(c["name"]), address_key(c["road"])), ()):
            if p["id"] not in claimed:
                take(c, p["id"], "address")
                break

    # ④ 동물병원·약국: 같은 건물(30m)·비슷한 이름 ("24시" 접두어·지점명 표기 변경). 약 100m 격자로 이웃만 본다
    by_cell = {}
    for p in free_prev():
        if p["category"] in SAME_BUILDING_CATEGORIES:
            by_cell.setdefault(grid_cell(p["lat"], p["lng"]), []).append(p)
    for c in pending():
        if c["category"] not in SAME_BUILDING_CATEGORIES:
            continue
        cc = core_name(c["name"], c["category"])
        if not cc:
            continue
        ci, cj = grid_cell(c["lat"], c["lng"])
        for p in (p for di in (-1, 0, 1) for dj in (-1, 0, 1) for p in by_cell.get((ci + di, cj + dj), ())):
            if p["id"] in claimed or p["category"] != c["category"]:
                continue
            pc = core_name(p["name"], p["category"])
            if pc and same_building_dup(cc, pc, c["category"]) and near(
                c["lat"], c["lng"], p["lat"], p["lng"], SAME_BUILDING_METERS
            ):
                take(c, p["id"], "building")
                break

    # 새 장소: 자기 id. 이미 다른 장소가 물려받은 id 와 겹치면 접미사로 피한다
    for c in pending():
        new_id, n = c["id"], 1
        while new_id in claimed:
            n += 1
            new_id = f"{c['id']}~{n}"
        final[c["id"]] = new_id
        claimed.add(new_id)
        stats["new"] += 1
    return final, stats


def read_previous_places(path):
    """이전 DB 의 장소 목록 (carry_forward_ids 입력 형식). 파일이 없거나 places 가 없으면 빈 목록."""
    if not path or not os.path.exists(path):
        return []
    db = sqlite3.connect(f"file:{path}?mode=ro", uri=True)
    try:
        rows = db.execute("SELECT id, name, category, roadAddress, lat, lng FROM places").fetchall()
    except sqlite3.Error:
        return []
    finally:
        db.close()
    return [{"id": i, "name": n, "category": c, "road": r, "lat": la, "lng": ln} for i, n, c, r, la, ln in rows]

# 데이터셋별로 이름이 다른 동반 가능 여부 컬럼 (하나는 반드시 존재해야 함)
PET_ALLOWED_COLUMNS = ("반려동물 동반 가능정보", "애완동물 출입 여부")


def read_rows(csv_path):
    """UTF-8(-sig) → CP949 순으로 인코딩을 판별해 전체 행을 읽는다."""
    last_err = None
    for enc in ("utf-8-sig", "cp949"):
        try:
            with open(csv_path, encoding=enc, newline="") as fh:
                return list(csv.DictReader(fh))
        except UnicodeDecodeError as e:
            last_err = e
    raise SystemExit(f"오류: {csv_path} 를 UTF-8/CP949 로 읽을 수 없음 ({last_err})")


def first_col(r, *names):
    """데이터셋별 컬럼명 차이를 흡수한다 (첫 번째로 존재하는 컬럼 값)."""
    for n in names:
        if n in r:
            return r[n]
    return None


FAR_FROM_DISTRICT_KM = 50.0


def far_from_district(places, limit_km=FAR_FROM_DISTRICT_KM):
    """주소의 시/군/구에 비해 좌표가 동떨어진 곳 → [(거리 km, 이름, 주소)] 먼 순.

    places: [(이름, 주소, 위도, 경도)]. 같은 시/군/구(5곳 이상) 장소들의 좌표 중앙값에서 limit_km 넘게 떨어진 곳이다.
    원본의 좌표 오타(위도 한 자리)가 이렇게 드러난다. 백령도·흑산도처럼 군청에서 먼 섬도 걸리므로 빼지는 않고
    빌드 출력에 알리기만 한다."""
    groups = {}
    for name, address, lat, lng in places:
        tokens = (address or "").split()
        if len(tokens) >= 2:
            groups.setdefault((tokens[0], tokens[1]), []).append((name, address, lat, lng))
    out = []
    for members in groups.values():
        if len(members) < 5:
            continue
        mid_lat = statistics.median(m[2] for m in members)
        mid_lng = statistics.median(m[3] for m in members)
        for name, address, lat, lng in members:
            km = math.hypot((lat - mid_lat) * 111.0, (lng - mid_lng) * 111.0 * math.cos(math.radians(lat)))
            if km > limit_km:
                out.append((round(km), name, address))
    return sorted(out, reverse=True)


CLOSED_NEAR_METERS = 100.0


# 폐업 기록 둘레에 영업 중인 인허가가 하나도 없을 때(fetch_closures.py 의 loose 표시)는 이름 표기가 달라도
# 이 거리 안의 비슷한 이름(same_building_dup)을 그 폐업한 곳으로 본다.
CLOSED_LOOSE_METERS = 50.0
_LOOSE = "~"  # read_closed 결과에서 느슨한 대조용 목록을 담는 키의 표식


def read_closed(path):
    """폐업 목록 → {(category, normalize_name): [(lat, lng)], (category, "~"): [(lat, lng, core_name)]}

    두 번째 꼴은 loose 열이 1인 기록만 담는다(옛 closed.csv 에는 그 열이 없다 → 비어 있음)."""
    closed = {}
    with open(path, encoding="utf-8", newline="") as f:
        for r in csv.DictReader(f):
            name = clean_name(r["name"])
            pos = float(r["lat"]), float(r["lng"])
            key = normalize_name(name)
            if key:
                closed.setdefault((r["category"], key), []).append(pos)
            core = core_name(name, r["category"])
            if core and (r.get("loose") or "").strip() == "1":
                closed.setdefault((r["category"], _LOOSE), []).append(pos + (core,))
    return closed


def is_closed(closed, category, name, lat, lng):
    """폐업한 곳인지: 같은 이름의 폐업 기록이 100m 안에 있거나, 둘레에 영업 중인 인허가가 없는 폐업 기록(loose)이
    50m 안에 비슷한 이름으로 있다 — "인성동물병원 출장전문" ↔ "인성동물병원(출장전문)", "셀메드미래약국" ↔ "미래약국"처럼
    기본 데이터셋과 인허가의 표기가 달라 이름이 정확히 맞지 않는 폐업을 잡는다."""
    if any(near(lat, lng, la, ln, CLOSED_NEAR_METERS)
           for la, ln in closed.get((category, normalize_name(name)), ())):
        return True
    loose = closed.get((category, _LOOSE))
    if not loose:
        return False
    core = core_name(name, category)
    return bool(core) and any(
        near(lat, lng, la, ln, CLOSED_LOOSE_METERS) and same_building_dup(core, c, category)
        for la, ln, c in loose
    )


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        sys.exit(1)
    args = sys.argv[1:]
    data_date = datetime.date.today().isoformat()
    for a in [a for a in args if a.startswith("--data-date")]:
        args.remove(a)
        if "=" not in a:
            raise SystemExit("오류: --data-date=YYYY-MM-DD 형식으로 지정")
        value = a.split("=", 1)[1]
        try:
            data_date = datetime.date.fromisoformat(value).isoformat()
        except ValueError:
            raise SystemExit(f"오류: 잘못된 --data-date 값 {value!r} (YYYY-MM-DD)")
    data_revision = 1
    for a in [a for a in args if a.startswith("--data-revision")]:
        args.remove(a)
        value = a.split("=", 1)[1] if "=" in a else ""
        if not value.isdigit() or int(value) < 1:
            raise SystemExit(f"오류: 잘못된 --data-revision 값 {value!r} (1 이상의 정수)")
        data_revision = int(value)
    closed = {}
    for a in [a for a in args if a.startswith("--closed")]:
        args.remove(a)
        if "=" not in a:
            raise SystemExit("오류: --closed=<폐업 CSV> 형식으로 지정")
        closed = read_closed(a.split("=", 1)[1])
    previous_path = None  # None = 출력 파일을 그대로 이전 DB 로 쓴다
    for a in [a for a in args if a.startswith("--previous")]:
        args.remove(a)
        if "=" not in a:
            raise SystemExit("오류: --previous=<이전 DB> 또는 --previous=none 형식으로 지정")
        previous_path = a.split("=", 1)[1]
    closed_ids = set()  # 폐업으로 뺀 장소 id (원본 CSV 의 중복 행을 한 번만 센다)
    if not args:
        print(__doc__)
        sys.exit(1)
    if args[-1].endswith(".db"):
        csv_paths, out_path = args[:-1], args[-1]
    else:
        csv_paths, out_path = args, "app/src/main/assets/petmap.db"
    if not csv_paths:
        print(__doc__)
        sys.exit(1)

    rows = {}  # id -> tuple (dedup: 첫 등장 유지 — 먼저 준 파일이 우선)
    by_name = {}  # normalize_name -> [(lat, lng, id)] (좌표가 다른 같은 가게 판정용)
    by_cell = {}  # grid_cell -> [(lat, lng, category, core_name, id)] (같은 건물·표기 다른 이름 판정용)
    # (정규화 이름, 도로명주소) -> id — 데이터셋마다 좌표가 수백 m 어긋나도(지오코딩 차이) 이름·주소가 같으면 같은 곳
    by_name_addr = {}

    def fill_blanks(kept_id, phone, hours, closed_days):
        """중복으로 버리는 행이 가진 전화·운영시간을, 남기는 장소의 빈 칸에 옮긴다(먼저 준 파일이 우선이라
        기본 데이터셋 행이 남는데, 그 행은 비어 있고 인허가·약국 정보 쪽에만 값이 있는 경우가 있다).
        휴무일은 운영시간과 한 벌이라 운영시간을 옮길 때만 함께 옮긴다. → 채운 칸 수"""
        kept = rows[kept_id]
        new_phone = kept[7] or phone
        new_hours, new_closed = (hours, kept[9] or closed_days) if hours and not kept[8] else (kept[8], kept[9])
        filled = (new_phone != kept[7]) + (new_hours != kept[8])
        if filled:
            rows[kept_id] = kept[:7] + (new_phone, new_hours, new_closed) + kept[10:]
        return filled
    # (카테고리, 전화 숫자열) -> [[id, lat, lng, 파일 순번, 정규화 이름]] (상호가 바뀐 같은 곳 판정용)
    by_phone = {}
    files = []
    for csv_path in csv_paths:
        file_rows = read_rows(csv_path)
        if not file_rows:
            raise SystemExit(f"오류: {csv_path} 에 데이터 행이 없음")
        files.append((csv_path, file_rows))
    # 구 개편: 중복 판정 전에 주소를 새 구 이름으로 맞춘다 — 전체 입력에서 "동 → 새 구"를 먼저 배운다
    districts = DistrictModernizer()
    for _, file_rows in files:
        for r in file_rows:
            try:
                pos = float((r.get("위도") or "").strip()), float((r.get("경도") or "").strip())
            except ValueError:
                pos = (None, None)
            districts.learn(normalize_sido(meaningful(r.get("도로명주소")) or ""),
                            normalize_sido((r.get("지번주소") or "").strip()), *pos)
    for file_index, (csv_path, file_rows) in enumerate(files):
        pet_col = next((c for c in PET_ALLOWED_COLUMNS if c in file_rows[0]), None)
        if pet_col is None:
            raise SystemExit(
                f"오류: {csv_path} 에 동반 가능 여부 컬럼({' / '.join(PET_ALLOWED_COLUMNS)})이 없음 — "
                "동반 가능 장소만 담는 앱 취지상 이 데이터셋은 넣을 수 없다"
            )
        added = filtered = near_dups = addr_dups = building_dups = closed_dups = renamed = moved = 0
        bad_names = livestock = phone_dups = filled = 0
        # 이 파일에 영업 중으로 실린 (카테고리, 정규화 이름) -> [(lat, lng)]. 앞 파일의 옛 상호가 여기에도
        # 따로 살아 있으면(같은 건물의 두 사업자) 상호 변경으로 보지 않는다.
        file_names = {}
        for r in file_rows:
            if (r.get(pet_col) or "").strip() != "Y":
                continue
            try:
                pos = float((r.get("위도") or "").strip()), float((r.get("경도") or "").strip())
            except ValueError:
                continue
            fkey = (category_name(r.get("카테고리3"), r.get("카테고리1")), normalize_name(clean_name(r.get("시설명"))))
            file_names.setdefault(fkey, []).append(pos)
        for r in file_rows:
            if (r.get(pet_col) or "").strip() != "Y":
                filtered += 1
                continue
            name = clean_name(r.get("시설명"))
            lat_s = (r.get("위도") or "").strip()
            lng_s = (r.get("경도") or "").strip()
            if not name or not lat_s or not lng_s:
                continue
            try:
                lat = float(lat_s); lng = float(lng_s)
            except ValueError:
                continue
            pid = f"{name}_{lat_s}_{lng_s}"
            if pid in rows:
                continue
            category = category_name(r.get("카테고리3"), r.get("카테고리1"))
            if not usable_name(name, category):
                bad_names += 1
                continue
            if livestock_only(name, category):
                livestock += 1
                continue
            phone = clean_phone(meaningful(first_col(r, "전화번호", "시설 전화번호")))
            hours, closed_days = meaningful(r.get("운영시간")), meaningful(r.get("휴무일"))
            key = normalize_name(name)
            twin = next((i for la, ln, i in by_name.get(key, ()) if near(lat, lng, la, ln)), None) if key else None
            if twin:
                near_dups += 1
                filled += fill_blanks(twin, phone, hours, closed_days)
                continue
            src_road = normalize_sido(meaningful(r.get("도로명주소")) or "")
            src_lot = normalize_sido((r.get("지번주소") or "").strip())
            new_road, new_lot = districts.apply(src_road, src_lot, lat, lng)
            addr = address_key(new_road)
            if key and addr and (key, addr) in by_name_addr:
                addr_dups += 1
                filled += fill_blanks(by_name_addr[(key, addr)], phone, hours, closed_days)
                continue
            if closed and is_closed(closed, category, name, lat, lng):
                if pid not in closed_ids:
                    closed_ids.add(pid)
                    closed_dups += 1
                continue
            core = core_name(name, category)
            ci, cj = grid_cell(lat, lng)
            pkey = phone_key(phone) if category in SAME_BUILDING_CATEGORIES else ""
            alias = category == "PHARMACY" and pharmacy_alias_dup(name)

            def other_number(other_id):
                """둘 다 전화번호가 있는데 서로 다르다 — '○○동물약국' 등록명 규칙을 쓰지 않는다(나란히 있는 다른 약국)"""
                other = phone_key(rows[other_id][7])
                return bool(pkey and other and pkey != other)

            twin = next((
                i for di in (-1, 0, 1) for dj in (-1, 0, 1)
                for la, ln, cat, c, i in by_cell.get((ci + di, cj + dj), ())
                if cat == category and (
                    (core and same_building_dup(core, c, category) and near(lat, lng, la, ln, SAME_BUILDING_METERS))
                    or (alias and near(lat, lng, la, ln, PHARMACY_ALIAS_METERS) and not other_number(i))
                )
            ), None) if category in SAME_BUILDING_CATEGORIES else None
            if twin:
                building_dups += 1
                filled += fill_blanks(twin, phone, hours, closed_days)
                continue
            # 같은 전화번호가 앞 파일에 다른 이름으로 있고 그 이름이 이 파일에는 없다 → 상호가 바뀐 같은 곳.
            # 앞 장소(id·동반 정보)는 그대로 두고 이름만 뒤 파일(인허가 = 현행 상호) 것으로 바꾼다.
            # 기본 데이터셋은 갱신이 느려 옛 상호가 남고, 상호만 바꾼 곳은 폐업 기록이 없어 폐업 정리에도 안 걸린다.
            # 표기만 다른 이름(name_variant)은 앞 이름을 유지하고 중복으로만 뺀다 — 인허가 등록명이 간판보다
            # 낫다는 보장이 없다("VI센트럴동물병원" ↔ "센트럴"). "○○동물약국" 식 등록명도 마찬가지.
            # 이름이 서로의 변형이면 300m 까지 같은 곳으로 본다(SAME_PHONE_VARIANT_METERS) — 이름까지 같은 경우는
            # 아래의 "이전" 규칙이 위치를 새 자리로 옮기므로 여기서 잡지 않는다.
            old = next((e for e in by_phone.get((category, pkey), ())
                        if e[3] != file_index and (
                            near(lat, lng, e[1], e[2], SAME_PHONE_METERS)
                            or (e[4] != key and near(lat, lng, e[1], e[2], SAME_PHONE_VARIANT_METERS)
                                and name_variant(name, rows[e[0]][1], category)))), None) if pkey else None
            if old and not any(near(old[1], old[2], la, ln) for la, ln in file_names.get((category, old[4]), ())):
                if alias or name_variant(name, rows[old[0]][1], category):
                    building_dups += 1
                    phone_dups += 1
                    filled += fill_blanks(old[0], phone, hours, closed_days)
                    continue
                kept = rows[old[0]]
                rows[old[0]] = kept[:1] + (name,) + kept[2:-1] + (sort_key(name),)
                old[4] = key
                if key:
                    by_name.setdefault(key, []).append((old[1], old[2], old[0]))
                oi, oj = grid_cell(old[1], old[2])
                by_cell.setdefault((oi, oj), []).append((old[1], old[2], category, core, old[0]))
                filled += fill_blanks(old[0], phone, hours, closed_days)
                renamed += 1
                continue
            road, lot = new_road or new_lot, new_lot
            # 같은 이름·같은 전화번호가 앞 파일에 다른 자리(150m 밖)로 있고 그 자리에는 이 파일의 같은 이름이 없다
            # → 이전한 같은 곳. 인허가는 이전하면 같은 기록의 주소가 바뀌므로 폐업 정리에 안 걸리고, 갱신이 느린
            # 기본 데이터셋의 옛 자리가 새 자리와 나란히 남는다. 앞 장소(id·동반 정보)는 두고 위치만 뒤 파일 것으로
            # 옮긴다. 주차는 옛 건물 얘기라 비운다. 같은 번호를 쓰는 두 지점이 모두 영업 중이면 옛 자리에도
            # 이 파일의 같은 이름이 있으므로(file_names) 이전으로 보지 않고 따로 둔다.
            gone = next((e for e in by_phone.get((category, pkey), ())
                         if e[3] != file_index and e[4] == key
                         and not any(near(e[1], e[2], la, ln) for la, ln in file_names.get((category, key), ()))),
                        None) if pkey and key else None
            if gone:
                kept = rows[gone[0]]
                rows[gone[0]] = kept[:3] + (road, lot, lat, lng) + kept[7:15] + (None,) + kept[16:]
                gone[1], gone[2] = lat, lng
                by_name[key].append((lat, lng, gone[0]))
                if addr:
                    by_name_addr.setdefault((key, addr), gone[0])
                by_cell.setdefault((ci, cj), []).append((lat, lng, category, core, gone[0]))
                filled += fill_blanks(gone[0], phone, hours, closed_days)
                moved += 1
                continue
            # 주차: Y/N → 1/0, 그 외(컬럼 없음 포함) → NULL
            parking_raw = (first_col(r, "주차 가능여부", "주차장 여부") or "").strip()
            parking = {"Y": 1, "N": 0}.get(parking_raw)
            # 요금: "변동"이 실측 63k/64k 로 정보가 없다시피 하다 → 노이즈로 보고 제외
            fee = meaningful(r.get("입장(이용료)가격 정보"))
            if fee == "변동":
                fee = None
            # 설명: 카테고리명을 반복한 값("동물약국" 등)이 대부분 → 실질 설명만 남긴다
            desc = meaningful(r.get("기본 정보_장소설명"))
            if desc == (r.get("카테고리3") or "").strip():
                desc = None
            restriction = meaningful(r.get("반려동물 제한사항"))
            pet_size = meaningful(r.get("입장 가능 동물 크기"))
            indoor = yn(r.get("장소(실내) 여부"))
            outdoor = yn(r.get("장소(실외)여부"))
            if restriction and any(h in restriction for h in OUTDOOR_ONLY_HINTS):
                indoor, outdoor = 0, 1
            rows[pid] = (
                pid, name, category, road,
                lot, lat, lng,
                phone, hours,
                closed_days, clean_homepage(meaningful(first_col(r, "홈페이지", "웹사이트"))),
                pet_size, restriction,
                indoor, outdoor,
                parking, fee, meaningful(r.get("애견 동반 추가 요금")), desc,
                parse_max_pet_kg(pet_size), sort_key(name),
            )
            if key:
                by_name.setdefault(key, []).append((lat, lng, pid))
                if addr:
                    by_name_addr.setdefault((key, addr), pid)
            by_cell.setdefault((ci, cj), []).append((lat, lng, category, core, pid))
            if pkey:
                by_phone.setdefault((category, pkey), []).append([pid, lat, lng, file_index, key])
            added += 1
        print(f"  {os.path.basename(csv_path)}: 동반가능 Y 이외 제외 {filtered}건, 신규 반영 {added}건, "
              f"이름·150m 중복 제외 {near_dups}건, 같은 이름·주소 중복 제외 {addr_dups}건, 같은 건물·비슷한 이름 중복 제외 {building_dups}건"
              + (f"(그중 같은 전화 {phone_dups}건)" if phone_dups else "")
              + (f", 같은 전화·상호 변경 반영 {renamed}건" if renamed else "")
              + (f", 같은 이름·전화 이전 반영 {moved}건" if moved else "")
              + (f", 인허가 폐업 제외 {closed_dups}곳" if closed else "")
              + (f", 산업동물·출장 전문 병원 제외 {livestock}곳" if livestock else "")
              + (f", 이름이 아닌 값 제외 {bad_names}건" if bad_names else "")
              + (f", 중복 행에서 빈 전화·운영시간 채움 {filled}칸" if filled else ""))

    ds = districts.stats
    if sum(ds.values()):
        print(f"  구 개편명 반영: 동 대응 {ds['dong']}곳, 단일 후보 {ds['single']}곳, 가까운 곳 기준 {ds['near']}곳"
              + (f", 정하지 못해 옛 이름 유지 {ds['unknown']}곳" if ds["unknown"] else ""))

    far = far_from_district([(t[1], t[3] or t[4], t[5], t[6]) for t in rows.values()])
    if far:
        print(f"  ! 좌표가 주소의 시/군/구에서 {FAR_FROM_DISTRICT_KM:.0f}km 넘게 떨어진 곳 {len(far)}곳 (먼 섬이 아니면 원본 좌표 오타):")
        for km, name, address in far[:10]:
            print(f"      {km}km  {name} — {address}")

    # 장소 id 안정화: 지우기 전에 이전 DB(기본은 덮어쓸 출력 파일)에서 같은 장소의 id 를 물려받는다
    if previous_path is None:
        previous_path = out_path
    previous = [] if previous_path == "none" else read_previous_places(previous_path)
    if previous:
        current = [
            {"id": t[0], "name": t[1], "category": t[2], "road": t[3], "lat": t[5], "lng": t[6]}
            for t in rows.values()
        ]
        mapping, stats = carry_forward_ids(current, previous)
        rows = {mapping[t[0]]: (mapping[t[0]],) + t[1:] for t in rows.values()}
        kept = sum(v for k, v in stats.items() if k != "new")
        print(f"  id 물려받기({os.path.basename(previous_path)} {len(previous)}곳): 동일 {stats['exact']}, "
              f"이름·150m {stats['near']}, 이름·주소 {stats['address']}, 같은 건물 {stats['building']}, "
              f"새 id {stats['new']} → 이전 장소 중 {kept}곳 id 유지")
    elif previous_path != "none":
        print(f"  id 물려받기: 이전 DB 없음({previous_path}) — 모든 장소가 새 id")

    if os.path.exists(out_path):
        os.remove(out_path)
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    db = sqlite3.connect(out_path)
    for ddl in DDL:
        db.execute(ddl)
    db.execute("INSERT INTO android_metadata VALUES ('ko_KR')")
    db.execute("INSERT INTO room_master_table (id, identity_hash) VALUES (42, ?)", (ROOM_IDENTITY_HASH,))
    db.executemany(
        "INSERT INTO places VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", rows.values()
    )
    build_fts(db)
    db.executemany(
        "INSERT INTO meta (`key`, `value`) VALUES (?, ?)",
        [(META_KEY_DATA_DATE, data_date), (META_KEY_DATA_REVISION, str(data_revision)),
         ("built_at", datetime.date.today().isoformat())],
    )
    db.execute(f"PRAGMA user_version={DB_VERSION}")
    db.commit()
    db.execute("VACUUM")
    db.close()
    closed_note = f", 인허가 폐업 제외 {len(closed_ids)}곳" if closed else ""
    print(f"✓ {out_path} 생성: 고유 장소 {len(rows)}건{closed_note}, 기준일 {data_date}"
          f"{f' ({data_revision}판)' if data_revision > 1 else ''}, v{DB_VERSION}")


if __name__ == "__main__":
    main()
