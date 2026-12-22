#!/usr/bin/env python3
"""
지방행정 인허가 데이터(LOCALDATA) "동물병원"·"동물약국" → build_db.py 입력 CSV 생성.

한국문화정보원 데이터셋에 빠진 동물병원을 채우기 위한 보조 입력이다. 전국 인허가 목록 중
영업/정상 상태인 곳만 넣는다(약 5,500곳). 기본 데이터셋과 이름·150m 이내로 겹치면
build_db.py 가 기본 데이터셋 쪽을 유지하므로 **마지막 인자**로 넘긴다.

사용법:
    python3 tools/fetch_hospitals.py [--dataset=animal_pharmacies] [--out=<CSV 경로>] [--csv=<로컬 원본 CSV>]
                                     [--cache=<좌표 캐시 JSON>] [--no-geocode] [--cache-only] [--allow-transient]
    # 기본 출력: tools/data/hospitals.csv (동물약국은 tools/data/pharmacies.csv)
    # 동물약국: 인허가 "동물용의약품 판매업"(영업/정상 약 13,700곳 — 대부분 일반 약국이 함께 등록) 중 기본 데이터셋에
    #   없는 곳을 채운다. 동물병원과 같은 방식으로 마지막 쪽 인자로 넘긴다.
    # 원본: https://file.localdata.go.kr/file/animal_hospitals/info (data.go.kr 15045050 "바로가기")
    #       브라우저 헤더가 없으면 403 이 나서 UA·Referer 를 붙여 받는다.

좌표: 원본은 Bessel 중부원점 TM(EPSG:5174, 보정계수 미적용 — lon_0 127.0028902777778)이다.
pyproj 없이 역 TM → Bessel 지심좌표 → 7변수 Helmert(EPSG:5174 의 towgs84) → WGS84 로 변환한다.
기존 DB 의 같은 이름 병원과 대조해 중앙값 오차 수 m 수준임을 확인했다(test_fetch_hospitals.py).

영업 중인데 원본 좌표가 빈 곳(병원 약 240·약국 약 710곳)은 주소를 지오코딩해 살린다 — 지오코딩 키
(fetch_restaurants.py 와 같은 키·같은 캐시 tools/data/geocode_cache.json)로. --no-geocode 면 예전처럼
제외한다. 결과가 원본 주소와 다른 시/군/구면 버린다(plausible — 2026 구 개편으로 이름만 바뀐 구는 같은 구로 본다).
--cache-only 는 캐시에 있는 좌표만 쓰고 새로 묻지 않는다(네트워크·키 불필요 — refresh_data.py --offline).
지오코딩 키가 없으면 캐시에 있는 좌표만 쓴다 — 이때 캐시에 답이 없는 주소가 남으면 CSV 를 쓰지 않고 멈춘다
(키 없는 체크아웃에서 수백 곳이 조용히 빠진 채 빌드되는 것을 막는다).
지오코딩 일시 오류로 좌표를 못 정한 곳이 남아도 멈춘다. 둘 다 --allow-transient 면 빼고 쓴다.

동물병원은 반려동물 동반이 전제이므로 "반려동물 동반 가능정보"=Y 로 넣고,
크기·실내외·제한사항은 정보 없음(NULL)으로 둔다.
"""
import csv
import math
import os
import re
import sys
import urllib.request

# LOCALDATA 파일 다운로드: /file/<dataset>/info 페이지, /file/download/<dataset>/info 가 CSV
LOCALDATA = "https://file.localdata.go.kr/file"
DATASET = "animal_hospitals"
# 데이터셋 → (카테고리3 = build_db.category_name 이 HOSPITAL/PHARMACY 로 매핑하는 값, 기본 출력 파일)
DATASETS = {
    "animal_hospitals": ("동물병원", "tools/data/hospitals.csv"),
    "animal_pharmacies": ("동물약국", "tools/data/pharmacies.csv"),
}
UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0 Safari/537.36"

sys.path.insert(0, os.path.dirname(__file__))
import build_db  # noqa: E402  (구 개편 대응표 공유)
from fetch_restaurants import OUT_COLUMNS  # noqa: E402  (build_db 입력 컬럼 규격 공유)

# --- EPSG:5174 → WGS84 -------------------------------------------------------
BESSEL_A = 6377397.155
BESSEL_F = 1 / 299.1528128
WGS84_A = 6378137.0
WGS84_F = 1 / 298.257223563
LAT0 = math.radians(38.0)
LON0 = math.radians(127.0028902777778)
X0, Y0, K0 = 200000.0, 500000.0, 1.0
# towgs84 (position vector): dx, dy, dz[m], rx, ry, rz[초], ds[ppm]
HELMERT = (-115.80, 474.99, 674.11, 1.16, -2.31, -1.63, 6.43)


def _meridian_arc(phi, a, e2):
    e4, e6 = e2 * e2, e2 * e2 * e2
    return a * ((1 - e2 / 4 - 3 * e4 / 64 - 5 * e6 / 256) * phi
                - (3 * e2 / 8 + 3 * e4 / 32 + 45 * e6 / 1024) * math.sin(2 * phi)
                + (15 * e4 / 256 + 45 * e6 / 1024) * math.sin(4 * phi)
                - (35 * e6 / 3072) * math.sin(6 * phi))


def _tm_inverse(easting, northing):
    """Bessel 타원체 횡메르카토르 역변환 (Snyder) → (lat, lon) 라디안."""
    a, f = BESSEL_A, BESSEL_F
    e2 = f * (2 - f)
    ep2 = e2 / (1 - e2)
    m = _meridian_arc(LAT0, a, e2) + (northing - Y0) / K0
    mu = m / (a * (1 - e2 / 4 - 3 * e2 * e2 / 64 - 5 * e2 ** 3 / 256))
    e1 = (1 - math.sqrt(1 - e2)) / (1 + math.sqrt(1 - e2))
    phi1 = (mu + (3 * e1 / 2 - 27 * e1 ** 3 / 32) * math.sin(2 * mu)
            + (21 * e1 ** 2 / 16 - 55 * e1 ** 4 / 32) * math.sin(4 * mu)
            + (151 * e1 ** 3 / 96) * math.sin(6 * mu)
            + (1097 * e1 ** 4 / 512) * math.sin(8 * mu))
    s, c, t = math.sin(phi1), math.cos(phi1), math.tan(phi1)
    c1 = ep2 * c * c
    t1 = t * t
    n1 = a / math.sqrt(1 - e2 * s * s)
    r1 = a * (1 - e2) / (1 - e2 * s * s) ** 1.5
    d = (easting - X0) / (n1 * K0)
    lat = phi1 - (n1 * t / r1) * (
        d * d / 2
        - (5 + 3 * t1 + 10 * c1 - 4 * c1 * c1 - 9 * ep2) * d ** 4 / 24
        + (61 + 90 * t1 + 298 * c1 + 45 * t1 * t1 - 252 * ep2 - 3 * c1 * c1) * d ** 6 / 720)
    lon = LON0 + (d - (1 + 2 * t1 + c1) * d ** 3 / 6
                  + (5 - 2 * c1 + 28 * t1 - 3 * c1 * c1 + 8 * ep2 + 24 * t1 * t1) * d ** 5 / 120) / c
    return lat, lon


def _geodetic_to_ecef(lat, lon, a, f):
    e2 = f * (2 - f)
    n = a / math.sqrt(1 - e2 * math.sin(lat) ** 2)
    return (n * math.cos(lat) * math.cos(lon), n * math.cos(lat) * math.sin(lon), n * (1 - e2) * math.sin(lat))


def _ecef_to_geodetic(x, y, z, a, f):
    e2 = f * (2 - f)
    lon = math.atan2(y, x)
    p = math.hypot(x, y)
    lat = math.atan2(z, p * (1 - e2))
    for _ in range(6):
        n = a / math.sqrt(1 - e2 * math.sin(lat) ** 2)
        lat = math.atan2(z + e2 * n * math.sin(lat), p)
    return lat, lon


def tm5174_to_wgs84(easting, northing):
    """EPSG:5174 (x=동향, y=북향) → (위도, 경도) WGS84 도."""
    lat, lon = _tm_inverse(easting, northing)
    x, y, z = _geodetic_to_ecef(lat, lon, BESSEL_A, BESSEL_F)
    dx, dy, dz, rx, ry, rz, ds = HELMERT
    sec = math.pi / (180 * 3600)
    rx, ry, rz, k = rx * sec, ry * sec, rz * sec, 1 + ds * 1e-6
    # position vector 규약 (proj towgs84 와 같음)
    x2 = dx + k * (x - rz * y + ry * z)
    y2 = dy + k * (rz * x + y - rx * z)
    z2 = dz + k * (-ry * x + rx * y + z)
    lat, lon = _ecef_to_geodetic(x2, y2, z2, WGS84_A, WGS84_F)
    return math.degrees(lat), math.degrees(lon)


# --- 변환 ---------------------------------------------------------------------
def read_source(path):
    for enc in ("utf-8-sig", "cp949"):
        try:
            with open(path, encoding=enc, newline="") as f:
                return list(csv.DictReader(f))
        except UnicodeDecodeError:
            continue
    raise SystemExit(f"오류: {path} 를 UTF-8/CP949 로 읽을 수 없음")


KOREA = (33.0, 38.7, 124.5, 132.0)  # 위도·경도 범위 — 벗어나면 원본 좌표 오류로 본다


def in_korea(lat, lng):
    return KOREA[0] <= lat <= KOREA[1] and KOREA[2] <= lng <= KOREA[3]


def source_coords(r):
    """원본 TM 좌표 → (위도, 경도). 비었거나 대한민국 범위 밖이면 None."""
    try:
        x = float((r.get("좌표정보(X)") or "").strip())
        y = float((r.get("좌표정보(Y)") or "").strip())
    except ValueError:
        return None
    lat, lng = tm5174_to_wgs84(x, y)
    return (lat, lng) if in_korea(lat, lng) else None


def geocode_queries(r):
    """좌표 없는 행을 지오코더에 물을 주소 후보(도로명 → 지번 순). 상세(층·호·건물명)는 뗀다."""
    out = []
    road = re.sub(r"\s+", " ", re.split(r"[,(]", (r.get("도로명주소") or ""))[0]).strip()
    if road:
        out.append(road)
    tokens = re.sub(r"\(.*?\)", " ", r.get("지번주소") or "").split()
    for i, t in enumerate(tokens):
        if i >= 2 and re.fullmatch(r"(산)?\d+(-\d+)?(번지)?", t):  # 번지까지만
            out.append(" ".join(tokens[:i + 1]))
            break
    return out


def sido_key(name):
    """시/도 이름을 옛·새 표기가 같아지는 두 글자로: "강원도"·"강원특별자치도" → 강원, "전라북도"·"전북특별자치도" → 전북.
    광주·전남은 통합(전남광주통합특별시)으로 한 시/도가 됐으므로 같은 키로 본다."""
    name = name.strip()
    key = name[0] + name[2] if len(name) == 4 and name.endswith("도") else name[:2]   # 충청북도 → 충북
    return "전남" if key == "광주" else key


def district_names(sido, district):
    """그 시/군/구를 가리킬 수 있는 이름들: 2026 구 개편으로 쪼개지거나 합쳐진 구는 옛·새 이름을 함께 돌려준다.
    인허가 원본은 "인천광역시 중구", 지오코더는 "인천광역시 제물포구"로 적는다 — 이름만 다르고 같은 곳이다."""
    names = {district}
    for (s, old), new in build_db.SPLIT_DISTRICTS.items():
        if sido_key(s) != sido_key(sido):
            continue
        if district == old:
            names.update(new)
        elif district in new:
            names.add(old)
    return names


def plausible(hit, r):
    """지오코딩 결과가 원본 주소와 같은 시/도·시/군/구인지 — 엉뚱한 동명 도로로 붙는 것을 막는다.

    시/군/구 이름만 보면 다른 시의 "중구"·"서구"가 통과한다(부산 중구 주소가 대구 중구로 풀려도 모른다).
    """
    lat, lng, road, jibun = hit
    if not in_korea(lat, lng):
        return False
    tokens = ((r.get("도로명주소") or "").strip() or (r.get("지번주소") or "").strip()).split()
    if len(tokens) < 2:
        return True
    found = (road or jibun).split()
    if found and sido_key(found[0]) != sido_key(tokens[0]):
        return False
    found_text = f"{road} {jibun}"
    return any(name in found_text for name in district_names(tokens[0], tokens[1]))


def locate_missing(source_rows, cache, fill):
    """영업 중인데 좌표가 없는 행을 주소로 지오코딩한다 → ({관리번호: (위도, 경도)}, 대상 수, 미정 수).

    fill(queries) 는 cache(주소 → [lat, lng, road, jibun] | None)를 채우는 함수다(fetch_restaurants.fill_cache).
    도로명주소로 먼저 묻고, 못 찾은 행만 지번주소로 다시 묻는다.
    미정 = 좌표를 못 얻었는데 물어볼 주소 중 캐시에 답이 없는 것이 남은 행. 지오코딩 일시 오류(또는 --cache-only 에서
    아직 묻지 않은 주소)라 "좌표 없음"으로 확정된 것이 아니다.
    """
    need = [r for r in source_rows
            if (r.get("영업상태명") or "").strip() == "영업/정상" and source_coords(r) is None]
    candidates = {id(r): geocode_queries(r) for r in need}

    def hit_for(r, upto):
        for q in candidates[id(r)][:upto]:
            hit = cache.get(q)
            if hit and plausible(hit, r):
                return hit
        return None

    fill([qs[0] for qs in candidates.values() if qs])
    fill([candidates[id(r)][1] for r in need if len(candidates[id(r)]) > 1 and not hit_for(r, 1)])
    located, undecided = {}, 0
    for r in need:
        hit = hit_for(r, 2)
        if hit:
            located[r.get("관리번호")] = (hit[0], hit[1])
        elif any(q not in cache for q in candidates[id(r)]):
            undecided += 1
    return located, len(need), undecided


# 인허가 원본 전화번호는 "0222377582"처럼 숫자만 붙어 있고, 일부는 지역번호 없이 국번부터 적혀 있다("22568275").
NATIONWIDE_PREFIXES = ("15", "16", "18")  # 1588-0000 같은 전국대표번호
AREA_MIN_SAMPLES = 5
AREA_MIN_SHARE = 0.8


def district(address):
    """주소의 시/도 + 시/군/구 ("경기도 광명시")"""
    return " ".join((address or "").split(" ")[:2])


def source_address(r):
    return (r.get("도로명주소") or "").strip() or (r.get("지번주소") or "").strip()


def landline_area(digits):
    """숫자열의 유선 지역번호("02", "031", "051"). 휴대전화(01x)·안심번호(050x)·인터넷전화(070)·080 과
    지역번호 없는 번호는 None. 051~055(부산·울산·대구·경북·경남)는 지역번호다 — "05" 로 뭉뚱그려 빼면 안 된다."""
    if len(digits) < 9 or digits[0] != "0" or digits[:2] in ("01", "07", "08") or digits.startswith("050"):
        return None
    return "02" if digits.startswith("02") else digits[:3]


def district_area_codes(source_rows):
    """시/군/구별 지역번호: 같은 원본의 온전한 유선번호에서 센다.
    시/도만으로는 틀린다 — 광명·과천은 02, 부천은 032 를 쓴다. 표본이 적거나 갈리는 곳은 넣지 않는다."""
    counts = {}
    for r in source_rows:
        d = re.sub(r"\D", "", r.get("전화번호") or "")
        area = landline_area(d)
        if area is None:
            continue
        by_area = counts.setdefault(district(source_address(r)), {})
        by_area[area] = by_area.get(area, 0) + 1
    codes = {}
    for key, by_area in counts.items():
        area, n = max(by_area.items(), key=lambda kv: kv[1])
        total = sum(by_area.values())
        if total >= AREA_MIN_SAMPLES and n / total >= AREA_MIN_SHARE:
            codes[key] = area
    return codes


# 번호 하나만 적은 표기: 숫자와 구분 기호(하이픈·공백·점), 지역번호를 감싼 괄호 "(02)123-4567"
SINGLE_NUMBER = re.compile(r"(?:\(?\d{2,4}\)|\d)[\d\s.\-]*")


def format_phone(raw, area=None):
    """전화번호를 "02-2237-7582" 꼴로 맞춘다. 지역번호 없이 국번부터 적힌 번호는 area(그 시/군/구의 지역번호)를 붙인다.
    자릿수가 맞지 않거나 지역번호를 알 수 없으면 원문을 그대로 둔다.

    번호 하나를 적은 것이 아니면 손대지 않는다 — 숫자만 뽑아 붙이면 다른 번호가 된다:
    "02-123-4567~8"(범위) → 02-1234-5678, "0311234567(내선 2)" → 031-1234-5672.
    이미 하이픈으로 나눠 적은 번호의 앞자리가 읽은 지역번호와 다를 때("0130-123-4567")도 그대로 둔다.
    """
    raw = (raw or "").strip()
    d = re.sub(r"\D", "", raw)
    if not d:
        return ""
    if not SINGLE_NUMBER.fullmatch(raw):
        return raw
    if d[0] != "0":
        if len(d) == 8 and d[:2] in NATIONWIDE_PREFIXES:
            return f"{d[:4]}-{d[4:]}"
        if area is None or len(d) not in (7, 8):
            return raw
        d = area + d
    if d.startswith("02"):
        prefix = 2
    elif d.startswith("050"):  # 0507 등 안심번호
        prefix = 4
    else:
        prefix = 3
    rest = d[prefix:]
    if len(rest) not in (7, 8):
        return raw
    groups = re.findall(r"\d+", raw)
    if len(groups) >= 3 and groups[0][0] == "0" and len(groups[0]) > prefix:
        return raw  # 적힌 앞자리가 지역번호보다 길다 — 어디서 끊을지 원문이 말하는 것과 다르다
    return f"{d[:prefix]}-{rest[:-4]}-{rest[-4:]}"


def no_key_stop(undecided, what, allow, why="지오코딩 키가 없고"):
    """캐시만 썼는데(지오코딩 키 없음·--cache-only) 캐시에 답이 없는 주소가 남았을 때 멈출 메시지(계속해도 되면 None).

    그대로 CSV 를 쓰면 좌표 없는 영업 중 사업장이 통째로 빠진다 — 이미 앱에 있던 수백 곳이 사라지지만
    refresh_data.py 의 감소 가드(전체 2%·카테고리 5%)에는 걸리지 않는 규모다.
    """
    if not undecided:
        return None
    if allow:
        print(f"  ! {what} {undecided}곳은 좌표 캐시에 없어 좌표를 정하지 못해 빠진다")
        return None
    return (f"중단: {what} {undecided}곳의 좌표를 정할 수 없다 — {why} 좌표 캐시에도 없는 주소다. "
            "출력 파일은 그대로 둔다.\n"
            "  local.properties 에 지오코딩 키를 넣고 다시 실행할 것(fetch_restaurants.py 참고). "
            "빼고 진행하려면 --allow-transient, 좌표 없는 곳을 모두 빼려면 --no-geocode")


def to_rows(source_rows, kind="동물병원", located=None):
    """영업/정상 + 좌표 있는 행 → build_db 입력 행. (제외 건수도 함께 돌려준다)

    located: 원본 좌표가 없는 행의 {관리번호: (위도, 경도)} — locate_missing 의 지오코딩 결과.
    """
    located = located or {}
    source_rows = list(source_rows)
    areas = district_area_codes(source_rows)
    out, skipped_status, skipped_coord = [], 0, 0
    for r in source_rows:
        if (r.get("영업상태명") or "").strip() != "영업/정상":
            skipped_status += 1
            continue
        coords = source_coords(r) or located.get(r.get("관리번호"))
        if not coords:
            skipped_coord += 1
            continue
        lat, lng = coords
        road = (r.get("도로명주소") or "").strip()
        jibun = (r.get("지번주소") or "").strip()
        row = {c: "" for c in OUT_COLUMNS}
        row.update({
            "시설명": (r.get("사업장명") or "").strip(),
            "카테고리1": "반려의료",
            "카테고리2": "반려동물 서비스",
            "카테고리3": kind,
            "위도": f"{lat:.7f}",
            "경도": f"{lng:.7f}",
            # 도로명주소가 없는 인허가 건은 지번주소로 채운다(지역 브라우징이 주소 첫 토큰을 쓴다)
            "도로명주소": road or jibun,
            "지번주소": jibun,
            "전화번호": format_phone(r.get("전화번호") or "", areas.get(district(road or jibun))),
            "반려동물 동반 가능정보": "Y",
            "최종작성일": (r.get("최종수정시점") or "")[:10],
        })
        if row["시설명"] and row["도로명주소"]:
            out.append(row)
        else:
            skipped_coord += 1
    return out, skipped_status, skipped_coord


def download(path, dataset=DATASET):
    """LOCALDATA 데이터셋 전체 CSV(cp949)를 받는다. 브라우저 UA·Referer 가 없으면 403."""
    req = urllib.request.Request(f"{LOCALDATA}/download/{dataset}/info", headers={
        "User-Agent": UA, "Referer": f"{LOCALDATA}/{dataset}/info", "Accept-Language": "ko-KR,ko",
    })
    with urllib.request.urlopen(req, timeout=120) as resp, open(path, "wb") as f:
        f.write(resp.read())


MAX_SOURCE_DROP = 0.02     # 원본 행 수가 직전 원본보다 이만큼 넘게 줄면 잘린 다운로드로 본다
SOURCE_HEADERS = ("관리번호", "사업장명", "영업상태명", "폐업일자", "도로명주소", "지번주소", "전화번호",
                  "좌표정보(X)", "좌표정보(Y)", "최종수정시점")
ALLOW_SHRINK = "--allow-shrink"


def source_problem(new_path, old_path):
    """새로 받은 인허가 원본을 써도 되는지 본다. → (문제 문구 | None, --force 로 넘길 수 있는지)"""
    rows = read_source(new_path)
    missing = [h for h in SOURCE_HEADERS if not rows or h not in rows[0]]
    if missing:
        return f"필요한 열이 없다({', '.join(missing)}) — 원본 형식이 바뀐 듯", False
    if os.path.exists(old_path):
        before = len(read_source(old_path))
        if before and (before - len(rows)) / before > MAX_SOURCE_DROP:
            return f"행이 {before:,} → {len(rows):,}건으로 줄었다 — 다운로드가 잘린 듯", True
    return None, False


def download_checked(path, dataset=DATASET, allow_shrink=False):
    """원본을 임시 파일로 받아 형식·행 수를 확인한 뒤에만 [path] 를 바꾼다.

    곧바로 덮어쓰면 잘린 다운로드가 그대로 쓰이고, 그 파일이 다음 갱신(refresh_data.py)의 "직전 원본"이 되어
    줄어든 것도 드러나지 않는다.
    """
    tmp = path + ".tmp"
    download(tmp, dataset)
    problem, forceable = source_problem(tmp, path)
    if problem and not (forceable and allow_shrink):
        raise SystemExit(f"중단: 인허가 {dataset} 원본 — {problem}\n  받은 파일: {tmp} (직전 원본은 그대로)"
                         + (f"\n  맞다면 {ALLOW_SHRINK} 로 다시 실행" if forceable else ""))
    os.replace(tmp, path)


def main():
    args = dict(a.split("=", 1) for a in sys.argv[1:] if a.startswith("--") and "=" in a)
    dataset = args.get("--dataset", DATASET)
    if dataset not in DATASETS:
        raise SystemExit(f"오류: --dataset 은 {', '.join(DATASETS)} 중 하나")
    kind, default_out = DATASETS[dataset]
    out_path = args.get("--out", default_out)
    src = args.get("--csv")
    os.makedirs(os.path.dirname(out_path) or ".", exist_ok=True)
    if not src:
        src = os.path.join(os.path.dirname(out_path) or ".", f"{dataset}_source.csv")
        print(f"다운로드: {LOCALDATA}/download/{dataset}/info")
        download_checked(src, dataset, ALLOW_SHRINK in sys.argv)
    source = read_source(src)
    located, missing = {}, 0
    if "--no-geocode" not in sys.argv:
        import fetch_restaurants as geo
        cache_path = args.get("--cache", os.path.join(os.path.dirname(out_path) or ".", "geocode_cache.json"))
        allow = geo.ALLOW_TRANSIENT in sys.argv
        if "--cache-only" in sys.argv:
            # 캐시에 없는 주소가 남으면 키가 없을 때와 같다 — 조용히 넘어가면 좌표 없는 영업 중 사업장이 빠진다
            located, missing, undecided = locate_missing(source, geo.load_cache(cache_path), lambda qs: 0)
            stop = no_key_stop(undecided, kind, allow, why="새로 묻지 않는데(--cache-only)")
            if stop:
                raise SystemExit(stop)
        elif geo.has_geocoding_key():
            cache = geo.load_cache(cache_path)
            located, missing, undecided = locate_missing(
                source, cache, lambda qs: geo.fill_cache(qs, cache, cache_path))
            stop = geo.transient_stop(undecided, kind, allow)
            if stop:
                raise SystemExit(stop)
        else:
            # 키가 없어도 이미 푼 주소는 캐시에 있다 — 통째로 제외하지 않고 캐시만으로 채운다
            print("  (지오코딩 키 없음 — 좌표 캐시에 있는 주소만 쓴다. 키: fetch_restaurants.py 참고)")
            located, missing, undecided = locate_missing(source, geo.load_cache(cache_path), lambda qs: 0)
            stop = no_key_stop(undecided, kind, allow)
            if stop:
                raise SystemExit(stop)
    rows, skipped_status, skipped_coord = to_rows(source, kind, located)
    with open(out_path, "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=OUT_COLUMNS)
        w.writeheader()
        w.writerows(rows)
    geocoded = f", 좌표 없는 {missing}곳 중 주소 지오코딩 {len(located)}곳" if missing else ""
    print(f"✓ {out_path}: {kind} {len(rows)}곳 (영업 외 제외 {skipped_status}, "
          f"좌표·주소 없음 제외 {skipped_coord}{geocoded})")


if __name__ == "__main__":
    main()
