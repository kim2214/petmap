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
    return f"{s // 60:02d}:{s % 60:02d}~{c // 60:02d}:{c % 60:02d}"


def format_hours(info):
    """약국 정보 한 건 → (운영시간, 휴무일). 요일 시각이 하나도 없으면 ("", "")."""
    week = []
    for d in range(1, 8):
        start, close = info.get(f"t{d}s", ""), info.get(f"t{d}c", "")
        # 값이 아예 없으면 휴무, 값이 있는데 읽을 수 없으면 정보 없음(휴무로 단정하지 않는다)
        week.append(day_range(start, close) if (start or close) else "closed")
    opens = [h for h in week if h and h != "closed"]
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
            if week[i] and week[i] != "closed":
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


class InfoIndex:
    """약국 정보의 위치·이름 색인."""

    def __init__(self, infos):
        self.cells, self.by_address = {}, {}
        for info in infos:
            try:
                lat, lng = float(info["lat"]), float(info["lng"])
            except (KeyError, ValueError):
                lat = lng = None
            entry = (info, lat, lng, bd.normalize_name(info["name"]), bd.core_name(info["name"], "PHARMACY"))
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

    def find(self, name, road, lat, lng):
        norm, core = bd.normalize_name(name), bd.core_name(name, "PHARMACY")
        same_name = [e for e in self._around(lat, lng, 2)
                     if e[3] == norm and bd.near(lat, lng, e[1], e[2], SAME_NAME_METERS)]
        if same_name:
            return min(same_name, key=lambda e: _distance_sq(lat, lng, e))[0]
        by_address = self.by_address.get((norm, bd.address_key(road)), [])
        if len(by_address) == 1:
            return by_address[0][0]
        building = [e for e in self._around(lat, lng, 1)
                    if bd.near(lat, lng, e[1], e[2], bd.SAME_BUILDING_METERS)
                    and bd.same_building_dup(core, e[4], "PHARMACY")]
        # 같은 건물에 후보가 여럿이면 어느 약국인지 알 수 없다
        return building[0][0] if len(building) == 1 else None


def _distance_sq(lat, lng, entry):
    return (lat - entry[1]) ** 2 + (lng - entry[2]) ** 2


def enrich(rows, infos):
    """rows(빌드 입력 CSV 행)의 빈 칸을 채운다. 반환: 집계 dict."""
    index = InfoIndex(infos)
    stats = {"rows": len(rows), "matched": 0, "hours": 0, "phone": 0}
    for row in rows:
        try:
            lat, lng = float(row["위도"]), float(row["경도"])
        except (KeyError, ValueError):
            continue
        info = index.find(row["시설명"], row.get("도로명주소", ""), lat, lng)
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
        if not row.get("전화번호", "").strip():
            phone = format_phone(info.get("tel", ""))
            if phone:
                row["전화번호"] = phone
                stats["phone"] += 1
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
          f"운영시간 {stats['hours']}곳·전화번호 {stats['phone']}곳 채움" + (" (dry-run, 저장 안 함)" if "--dry-run" in args else ""))


if __name__ == "__main__":
    main()
