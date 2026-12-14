#!/usr/bin/env python3
"""
인허가 동물약국 목록(tools/data/pharmacies.csv)의 빈 운영시간·휴무일·전화번호를
국립중앙의료원 "전국 약국 정보 조회 서비스"로 채운다.

인허가 원본에는 운영시간이 없어 앱의 "영업중" 필터에서 약국 절반이 늘 빠진다. 약국 정보 서비스는
요일별 시작·종료 시각과 전화번호, WGS84 좌표를 준다(전국 약 25,000곳).

사용법:
    python3 tools/fetch_pharmacy_hours.py [--csv=<받아 둔 원본>] [--target=tools/data/pharmacies.csv] [--dry-run]
    # 원본은 tools/data/pharmacy_info.csv 로 남긴다. --csv 를 주면 내려받지 않고 그 파일을 쓴다.
    # fetch_hospitals.py --dataset=animal_pharmacies 뒤, build_db.py 앞에 실행한다(refresh_data.py 가 순서대로 부른다).

서비스 키: local.properties 의 public.data.serviceKey 또는 환경변수 PUBLIC_DATA_SERVICE_KEY
(공공데이터포털에서 "국립중앙의료원_전국 약국 정보 조회 서비스" 활용신청).

같은 약국 판정 (가까운 후보부터, 어느 것도 아니면 채우지 않는다):
- 정규화 이름이 같고 150m 안, 또는 정규화 이름과 도로명주소(쉼표·괄호 앞)가 같음
- 같은 건물(30m) 안에서 일반어("약국"·"온누리" 등)를 뗀 이름이 같거나 뒷부분이 같음 — build_db.py 의 약국 중복 규칙
값이 이미 있는 칸은 건드리지 않는다.

운영시간 표기는 앱 OpeningHours 가 읽는 형식에 맞춘다: "월~금 09:00~19:00, 토 09:00~14:00" + 휴무일 "매주 일요일, 법정공휴일".
시각이 없는 요일은 휴무로 적는다. 자정을 넘기는 종료 시각은 "18:00~25:00"처럼 24시 넘는 표기를 그대로 쓴다.
"""
import csv
import os
import re
import sys
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_db as bd  # noqa: E402
import fetch_hospitals as lo  # noqa: E402
from fetch_restaurants import read_props  # noqa: E402

API_URL = "https://apis.data.go.kr/B552657/ErmctInsttInfoInqireService/getParmacyFullDown"
PAGE_SIZE = 1000
KEY_PROP = "public.data.serviceKey"
KEY_ENV = "PUBLIC_DATA_SERVICE_KEY"
DEFAULT_TARGET = "tools/data/pharmacies.csv"
INFO_NAME = "pharmacy_info.csv"

DAYS = "월화수목금토일"
HOLIDAY = 8  # dutyTime8: 공휴일
INFO_FIELDS = ["hpid", "name", "addr", "tel", "lat", "lng"] + [
    f"t{d}{x}" for d in range(1, HOLIDAY + 1) for x in "sc"
]
SAME_NAME_METERS = 150.0


def service_key(props=None):
    props = read_props() if props is None else props
    return (os.environ.get(KEY_ENV) or props.get(KEY_PROP) or "").strip()


def has_service_key(props=None):
    return bool(service_key(props))


def fetch_page(key, page, size=PAGE_SIZE):
    query = urllib.parse.urlencode({"serviceKey": key, "pageNo": page, "numOfRows": size})
    with urllib.request.urlopen(f"{API_URL}?{query}", timeout=120) as resp:
        root = ET.fromstring(resp.read())
    code = root.findtext("header/resultCode")
    if code != "00":
        message = root.findtext("header/resultMsg") or root.findtext(".//returnAuthMsg") or "응답 형식이 다름"
        raise SystemExit(f"오류: 약국 정보 서비스 응답 {code}: {message}")
    total = int(root.findtext("body/totalCount") or 0)
    return [parse_item(item) for item in root.iter("item")], total


def parse_item(item):
    def text(tag):
        return (item.findtext(tag) or "").strip()

    row = {
        "hpid": text("hpid"), "name": text("dutyName"), "addr": text("dutyAddr"), "tel": text("dutyTel1"),
        "lat": text("wgs84Lat"), "lng": text("wgs84Lon"),
    }
    for d in range(1, HOLIDAY + 1):
        row[f"t{d}s"] = text(f"dutyTime{d}s")
        row[f"t{d}c"] = text(f"dutyTime{d}c")
    return row


def download(key, path):
    rows, page = [], 1
    while True:
        items, total = fetch_page(key, page)
        rows.extend(items)
        if not items or len(rows) >= total:
            break
        page += 1
    if len(rows) < 10_000:
        raise SystemExit(f"오류: 약국 정보가 {len(rows)}건뿐 — 응답이 잘린 것으로 보고 중단")
    with open(path, "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=INFO_FIELDS)
        w.writeheader()
        w.writerows(rows)
    return rows


def read_info(path):
    with open(path, encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f))


def day_range(start, close):
    """"0900","1800" → "09:00~18:00". 형식이 다르거나 시작·종료가 같으면 None (그 요일은 정보 없음)."""
    if not (len(start) == 4 and len(close) == 4 and start.isdigit() and close.isdigit()):
        return None
    s, c = int(start[:2]) * 60 + int(start[2:]), int(close[:2]) * 60 + int(close[2:])
    if int(start[2:]) >= 60 or int(close[2:]) >= 60 or s >= 24 * 60 or c > 48 * 60:
        return None
    if c == s or (s, c) == (0, 0):
        return None
    if c < s:  # "2200~0200" 처럼 자정을 넘기는 표기 → 26:00
        c += 24 * 60
    # 자정을 넘기는 값 중 오타로 보이는 것은 버린다: 다음 날 LATEST_OVERNIGHT_CLOSE 보다 늦게 닫거나("1900~1600" →
    # 19:00~40:00), MAX_OVERNIGHT_HOURS 이상 여는 값(19시를 잘못 적은 "0900~2900"). 꼬박 24시간("0600~3000")과
    # 새벽까지 여는 심야 약국("0830~2800")은 그대로 둔다.
    if c > 24 * 60:
        too_long = c - s >= MAX_OVERNIGHT_HOURS * 60 and c - s != 24 * 60
        if too_long or c - 24 * 60 > LATEST_OVERNIGHT_CLOSE * 60:
            return None
    return f"{s // 60:02d}:{s % 60:02d}~{c // 60:02d}:{c % 60:02d}"


MAX_OVERNIGHT_HOURS = 20
LATEST_OVERNIGHT_CLOSE = 9  # 시 — 밤샘 영업이 다음 날 이 시각보다 늦게 끝나면 오타로 본다
SAME_ADDRESS_METERS = 1000.0  # 시/군/구 표기가 달라도(구 개편) 같은 도로명·번호로 볼 좌표 거리
UNKNOWN = "변동"  # 앱(OpeningHours)이 "수 변동" 을 그 요일 판단 불가로 읽는다


def format_hours(info):
    """약국 정보 한 건 → (운영시간, 휴무일). 요일 시각이 하나도 없으면 ("", "")."""
    week = []
    for d in range(1, 8):
        start, close = info.get(f"t{d}s", ""), info.get(f"t{d}c", "")
        # 값이 아예 없으면 휴무, 값이 있는데 읽을 수 없으면 정보 없음(휴무로 단정하지 않는다).
        # 정보 없는 요일을 그냥 빼면 앱이 그 요일을 영업 종료로 판정하므로 "수 변동" 으로 적는다.
        week.append((day_range(start, close) or UNKNOWN) if (start or close) else "closed")
    opens = [h for h in week if h not in ("closed", UNKNOWN)]
    if not opens:
        return "", ""

    if all(h == opens[0] for h in week):
        segments = [f"매일 {opens[0]}"]
    else:
        segments, i = [], 0
        while i < 7:
            j = i
            while j + 1 < 7 and week[j + 1] == week[i]:
                j += 1
            if week[i] != "closed":
                label = DAYS[i] if i == j else f"{DAYS[i]}~{DAYS[j]}"
                segments.append(f"{label} {week[i]}")
            i = j + 1

    holiday_start, holiday_close = info.get(f"t{HOLIDAY}s", ""), info.get(f"t{HOLIDAY}c", "")
    holiday = day_range(holiday_start, holiday_close)
    # 매일 같은 시간이면 공휴일도 같은 시간이라 따로 적지 않는다
    if holiday and segments != [f"매일 {holiday}"]:
        segments.append(f"법정공휴일 {holiday}")

    closed_days = [DAYS[i] for i, h in enumerate(week) if h == "closed"]
    closed = []
    if len(closed_days) == 1:
        closed.append(f"매주 {closed_days[0]}요일")
    elif closed_days:
        closed.append("매주 " + ", ".join(closed_days))
    if not (holiday_start or holiday_close):
        closed.append("법정공휴일")
    return ", ".join(segments), ", ".join(closed)


def format_phone(tel):
    digits = "".join(ch for ch in tel if ch.isdigit())
    return lo.format_phone(tel) if 8 <= len(digits) <= 12 else ""


ROAD_AND_NUMBER = re.compile(r"(\S*[로길])\s+(\d+(?:-\d+)?)")


def road_key(address):
    """도로명주소 → (시/군/구, 도로명, 건물번호). 표기가 제각각인 주소("서울 종로구 지봉로 39-1   (창신동)" ·
    "서울특별시 종로구 지봉로 39-1, 1층")를 같은 건물끼리 맞춘다. 지번주소처럼 도로명이 없으면 None.

    시/군/구는 둘째 토큰이다 — 시/도는 "서울"·"서울특별시"로, 구는 "부천시 오정구"·"부천시"로 갈린다.
    구 개편("인천 서구" → "서해구")으로 이것마저 다를 수 있어, 같은 건물 판정은 도로명·건물번호로 한다.
    """
    tokens = (address or "").split()
    m = ROAD_AND_NUMBER.search(" ".join(tokens[2:]))
    return (tokens[1], m.group(1), m.group(2)) if m else None


def same_phone(a, b):
    """뒤 7자리가 같으면 같은 번호 (지역번호 유무·하이픈 차이를 넘긴다)"""
    a, b = re.sub(r"\D", "", a or ""), re.sub(r"\D", "", b or "")
    return len(a) >= 7 and a[-7:] == b[-7:]


WELL_FORMED_PHONE = re.compile(r"0\d{1,3}-\d{3,4}-\d{4}|1[568]\d{2}-\d{4}")


def area_code(phone):
    """유선 지역번호("02", "031"). 휴대전화·안심번호·인터넷전화·대표번호는 지역이 없어 None."""
    return lo.landline_area(re.sub(r"\D", "", phone or ""))


def wrong_phone(current, info_phone, district_area):
    """인허가 원본의 번호가 틀렸다고 볼 수 있어 약국 정보의 번호로 바꿔도 되는지.

    - 번호 꼴이 깨졌다("02022088", "02087032720" — 자리가 빠지거나 남은 번호)
    - 지역번호가 그 시/군/구의 것이 아닌데 약국 정보의 번호는 맞다(서대문구 약국의 052 번호)
    꼴이 멀쩡하고 지역도 맞는 번호는 서로 달라도 건드리지 않는다 — 어느 쪽이 최신인지 알 수 없다.
    """
    if same_phone(current, info_phone) or not WELL_FORMED_PHONE.fullmatch(info_phone):
        return False  # 약국 정보 쪽도 꼴이 깨졌으면("031023710052") 바꿔 봐야 틀린 번호다
    # 하이픈만 없는 멀쩡한 번호("021112222")를 깨진 번호로 보지 않도록 꼴을 맞춘 뒤 판단한다
    if not WELL_FORMED_PHONE.fullmatch(lo.format_phone(current)):
        return True
    mine, theirs = area_code(current), area_code(info_phone)
    return bool(district_area and mine and mine != district_area and theirs == district_area)


class InfoIndex:
    """약국 정보의 위치·이름 색인. 항목: (info, 위도, 경도, 정규화 이름, 핵심 이름, road_key)"""

    def __init__(self, infos):
        self.cells, self.by_address, self.by_road = {}, {}, {}
        for info in infos:
            try:
                lat, lng = float(info["lat"]), float(info["lng"])
            except (KeyError, ValueError):
                lat = lng = None
            entry = (info, lat, lng, bd.normalize_name(info["name"]), bd.core_name(info["name"], "PHARMACY"),
                     road_key(info.get("addr", "")))
            if entry[3] and entry[5]:
                self.by_road.setdefault((entry[3], entry[5][1:]), []).append(entry)
            if lat is not None:
                self.cells.setdefault(bd.grid_cell(lat, lng), []).append(entry)
            key = (entry[3], bd.address_key(info.get("addr", "")))
            if key[0] and key[1]:
                self.by_address.setdefault(key, []).append(entry)

    def _around(self, lat, lng, reach):
        cy, cx = bd.grid_cell(lat, lng)
        for dy in range(-reach, reach + 1):
            for dx in range(-reach, reach + 1):
                yield from self.cells.get((cy + dy, cx + dx), ())

    def at_address(self, name, road, lat, lng):
        """같은 이름 + 같은 도로명·건물번호인 약국 정보. 하나로 정해지지 않으면 None.

        도로명·번호는 다른 도시에도 있으므로("중앙로 10") 시/군/구가 같거나 좌표가 SAME_ADDRESS_METERS 안이어야 한다.
        """
        place = road_key(road)
        if place is None:
            return None
        found = [e for e in self.by_road.get((bd.normalize_name(name), place[1:]), [])
                 if e[5][0] == place[0] or (e[1] is not None and bd.near(lat, lng, e[1], e[2], SAME_ADDRESS_METERS))]
        return found[0][0] if len(found) == 1 else None

    def find(self, name, road, lat, lng, phone="", taken=None):
        """이 약국의 정보를 찾는다.

        taken: {id(info): (위도, 경도)} — 주소 일치로 그 정보를 가져간 약국의 위치. 거기서 SAME_NAME_METERS 넘게
        떨어진 약국에는 좌표만으로 다시 주지 않는다(약국 정보의 주소는 옮겨 갔는데 좌표가 옛 자리인 경우).
        가까운 같은 이름 행은 같은 약국의 중복 인허가라 build_db 가 하나로 합치므로 같은 정보를 줘도 된다.
        """
        taken = taken or {}

        def free(e):
            owner = taken.get(id(e[0]))
            return owner is None or bd.near(lat, lng, owner[0], owner[1], SAME_NAME_METERS)

        # ① 같은 이름 + 같은 도로명·건물번호. 좌표보다 먼저 본다 — 약국 정보의 좌표가 틀렸거나 같은 이름의
        #    약국이 근처에 있으면, 좌표만으로는 다른 약국의 시간·전화가 붙는다.
        exact = self.at_address(name, road, lat, lng)
        if exact is not None:
            return exact
        norm, core = bd.normalize_name(name), bd.core_name(name, "PHARMACY")
        place = road_key(road)

        def plausible(e):
            if not free(e):
                return False
            # 시/군/구도 도로명도 다르면 다른 동네 약국이 좌표 오류로 옆에 찍힌 것이다(안양 ← 오산). 전화가 같으면 예외.
            # 한두 번지 차이·모퉁이 건물·구 개편은 같은 약국인 경우가 대부분이라 받는다.
            return (place is None or e[5] is None or e[5][0] == place[0] or e[5][1] == place[1]
                    or same_phone(phone, e[0].get("tel", "")))

        # ② 같은 이름 + 150m
        same_name = [e for e in self._around(lat, lng, 2)
                     if e[3] == norm and bd.near(lat, lng, e[1], e[2], SAME_NAME_METERS) and plausible(e)]
        if same_name:
            return min(same_name, key=lambda e: _distance_sq(lat, lng, e))[0]
        by_address = [e for e in self.by_address.get((norm, bd.address_key(road)), []) if free(e)]
        if len(by_address) == 1:
            return by_address[0][0]
        building = [e for e in self._around(lat, lng, 1)
                    if bd.near(lat, lng, e[1], e[2], bd.SAME_BUILDING_METERS)
                    and bd.same_building_dup(core, e[4], "PHARMACY") and plausible(e)]
        # 같은 건물에 후보가 여럿이면 어느 약국인지 알 수 없다
        return building[0][0] if len(building) == 1 else None


def _distance_sq(lat, lng, entry):
    return (lat - entry[1]) ** 2 + (lng - entry[2]) ** 2


def enrich(rows, infos):
    """rows(빌드 입력 CSV 행)의 빈 칸을 채운다. 반환: 집계 dict."""
    index = InfoIndex(infos)
    stats = {"rows": len(rows), "matched": 0, "hours": 0, "phone": 0, "phone_fixed": 0}
    areas = lo.district_area_codes(rows)  # 시/군/구 → 지역번호 (이 약국들의 번호에서 센 것)
    located = []
    for row in rows:
        try:
            located.append((row, float(row["위도"]), float(row["경도"])))
        except (KeyError, ValueError):
            continue
    # 주소까지 일치한 약국이 가져간 정보는 멀리 있는 같은 이름 약국에 또 붙이지 않는다(find 참고)
    taken = {}
    for row, lat, lng in located:
        exact = index.at_address(row["시설명"], row.get("도로명주소", ""), lat, lng)
        if exact is not None:
            taken[id(exact)] = (lat, lng)
    for row, lat, lng in located:
        info = index.find(row["시설명"], row.get("도로명주소", ""), lat, lng, row.get("전화번호", ""), taken)
        if info is None:
            continue
        stats["matched"] += 1
        if not row.get("운영시간", "").strip():
            hours, closed = format_hours(info)
            if hours:
                row["운영시간"] = hours
                if not row.get("휴무일", "").strip():
                    row["휴무일"] = closed
                stats["hours"] += 1
        phone = format_phone(info.get("tel", ""))
        current = row.get("전화번호", "").strip()
        if phone and not current:
            row["전화번호"] = phone
            stats["phone"] += 1
        elif phone and wrong_phone(current, phone, areas.get(lo.district(lo.source_address(row)))):
            row["전화번호"] = phone
            stats["phone_fixed"] += 1
    return stats


def main():
    args = dict(a.split("=", 1) if "=" in a else (a, "") for a in sys.argv[1:])
    unknown = set(args) - {"--csv", "--target", "--dry-run"}
    if unknown:
        raise SystemExit(__doc__.strip() + f"\n\n오류: 모르는 옵션 {', '.join(sorted(unknown))}")
    target = args.get("--target") or DEFAULT_TARGET
    if not os.path.exists(target):
        raise SystemExit(f"오류: {target} 없음 — 먼저 fetch_hospitals.py --dataset=animal_pharmacies 실행")

    if args.get("--csv"):
        infos = read_info(args["--csv"])
    else:
        key = service_key()
        if not key:
            raise SystemExit(f"오류: 서비스 키 없음. local.properties 에 {KEY_PROP} 를 넣거나 --csv 로 받아 둔 원본을 지정")
        infos = download(key, os.path.join(os.path.dirname(target) or ".", INFO_NAME))

    with open(target, encoding="utf-8", newline="") as f:
        reader = csv.DictReader(f)
        fields, rows = reader.fieldnames, list(reader)
    stats = enrich(rows, infos)
    if "--dry-run" not in args:
        with open(target, "w", encoding="utf-8", newline="") as f:
            w = csv.DictWriter(f, fieldnames=fields)
            w.writeheader()
            w.writerows(rows)
    print(f"✓ {target}: 약국 정보 {len(infos)}건과 대조 — {stats['rows']}곳 중 {stats['matched']}곳 일치, "
          f"운영시간 {stats['hours']}곳·전화번호 {stats['phone']}곳 채움, 틀린 전화번호 {stats['phone_fixed']}곳 교정" + (" (dry-run, 저장 안 함)" if "--dry-run" in args else ""))


if __name__ == "__main__":
    main()
