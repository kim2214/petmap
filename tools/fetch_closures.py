#!/usr/bin/env python3
"""
지방행정 인허가 데이터(LOCALDATA)의 폐업 기록 → build_db.py 의 --closed 입력 CSV 생성.

한국문화정보원 데이터셋은 갱신이 느려 이미 문을 닫은 동물병원·동물약국이 남아 있다(2026-10 기준 약 1,400곳).
인허가 데이터에서 **폐업·취소 기록만 있고 같은 이름의 영업/정상 기록은 근처(100m)에 없는** 사업장을 뽑아,
build_db.py 가 같은 업종·같은 이름·100m 안의 장소를 빼게 한다. 같은 자리에서 이름을 바꿔 다시 연 곳은
새 이름이 영업/정상으로 따로 들어오므로 옛 이름을 빼는 것이 맞다. 휴업은 일시적이라 제외하지 않는다.

사용법:
    python3 tools/fetch_closures.py [--out=<CSV 경로>] [--hospitals=<원본 CSV>] [--pharmacies=<원본 CSV>] [--no-geocode] [--cache-only]
    # 기본 출력: tools/data/closed.csv → build_db.py --closed=tools/data/closed.csv
    # 원본을 주지 않으면 tools/data/<dataset>_source.csv 로 내려받는다(fetch_hospitals.py 와 같은 방식).
"""
import csv
import os
import sys

sys.path.insert(0, os.path.dirname(__file__))
import build_db  # noqa: E402
import fetch_hospitals as lo  # noqa: E402  (LOCALDATA 다운로드·좌표 변환 공용)
import fetch_restaurants as geo  # noqa: E402  (지오코딩 캐시 공용)

# LOCALDATA 데이터셋 → 앱 카테고리 (build_db.category_name 결과와 같은 값)
DATASETS = {"animal_hospitals": "HOSPITAL", "animal_pharmacies": "PHARMACY"}
CLOSED_STATUSES = ("폐업", "취소/말소/만료/정지/중지")
OPEN_STATUS = "영업/정상"
NEAR_METERS = 100.0
# 이 거리 안에 영업 중인 인허가가 하나도 없는 폐업 기록은 loose=1 — build_db.py 가 이름 표기가 달라도
# (기본 데이터셋 "셀메드미래약국" ↔ 인허가 "미래약국") 그 자리의 비슷한 이름을 폐업으로 본다.
# 둘레에 영업 중인 곳이 있으면 같은 건물의 다른 사업자·이름을 바꿔 다시 허가받은 곳일 수 있어 정확한 이름만 본다.
LOOSE_CLEAR_METERS = 150.0
OUT_COLUMNS = ["category", "name", "lat", "lng", "status", "closedDate", "loose"]


def closed_rows(source_rows, category, located=None):
    """폐업 기록 중 같은 이름의 영업/정상 기록이 100m 안에 없는 것만.

    located: 원본 좌표가 빈 영업 중 사업장의 {관리번호: (위도, 경도)}(fetch_hospitals.locate_missing).
    같은 자리에 다시 허가받으면서 좌표가 비어 들어온 곳을 폐업으로 오인하지 않게 한다.

    loose: 폐업도 말소도 아닌 기록(영업·휴업 등, 이름 무관)이 150m 안에 하나도 없으면 "1".
    """
    located = located or {}
    open_by_name = {}
    alive = {}  # 약 1km 격자 -> [(lat, lng)] — 폐업이 아닌 모든 기록
    closed = []
    for r in source_rows:
        status = (r.get("영업상태명") or "").strip()
        name = (r.get("사업장명") or "").strip()
        pos = lo.source_coords(r)
        if pos is None and status == OPEN_STATUS:
            pos = located.get(r.get("관리번호"))
        if not name or pos is None:
            continue
        if status not in CLOSED_STATUSES:
            alive.setdefault((int(pos[0] * 100), int(pos[1] * 100)), []).append(pos)
        key = build_db.normalize_name(build_db.clean_name(name))
        if not key:
            continue
        if status == OPEN_STATUS:
            open_by_name.setdefault(key, []).append(pos)
        elif status in CLOSED_STATUSES:
            closed.append((key, name, pos, status, (r.get("폐업일자") or "").strip()))

    def anything_alive_near(lat, lng):
        ci, cj = int(lat * 100), int(lng * 100)
        return any(build_db.near(lat, lng, la, ln, LOOSE_CLEAR_METERS)
                   for di in (-1, 0, 1) for dj in (-1, 0, 1)
                   for la, ln in alive.get((ci + di, cj + dj), ()))

    out = []
    for key, name, (lat, lng), status, closed_date in closed:
        if any(build_db.near(lat, lng, la, ln, NEAR_METERS) for la, ln in open_by_name.get(key, ())):
            continue  # 같은 자리에서 다시 영업 중 (재개업·재허가)
        out.append({
            "category": category, "name": name, "lat": f"{lat:.7f}", "lng": f"{lng:.7f}",
            "status": status, "closedDate": closed_date,
            "loose": "" if anything_alive_near(lat, lng) else "1",
        })
    return out


def main():
    args = dict(a.split("=", 1) for a in sys.argv[1:] if a.startswith("--") and "=" in a)
    out_path = args.get("--out", "tools/data/closed.csv")
    data_dir = os.path.dirname(out_path) or "."
    os.makedirs(data_dir, exist_ok=True)
    # 좌표 없는 영업 중 사업장은 fetch_hospitals.py 와 같은 캐시로 지오코딩해 "같은 자리 영업 중" 판정에 넣는다
    cache_path = args.get("--cache", os.path.join(data_dir, "geocode_cache.json"))
    # --cache-only: 캐시에 있는 좌표만 쓰고 새로 묻지 않는다(네트워크·키 불필요).
    # 지오코딩 키가 없을 때도 같다 — 캐시를 아예 안 쓰면 좌표 없는 영업 중 사업장이 "같은 자리 영업 중" 판정에서
    # 빠져, 재허가받은 곳이 폐업으로 잡힌다.
    cache_only = "--cache-only" in sys.argv or not geo.has_geocoding_key()
    use_cache = "--no-geocode" not in sys.argv
    cache = geo.load_cache(cache_path) if use_cache else None
    rows = []
    for dataset, category in DATASETS.items():
        src = args.get("--" + dataset.split("_", 1)[1])  # --hospitals / --pharmacies
        if not src:
            src = os.path.join(data_dir, f"{dataset}_source.csv")
            print(f"다운로드: {dataset}")
            lo.download_checked(src, dataset, lo.ALLOW_SHRINK in sys.argv)
        source = lo.read_source(src)
        located = {}
        if cache is not None:
            fill = (lambda qs: 0) if cache_only else (lambda qs: geo.fill_cache(qs, cache, cache_path))
            located, _, undecided = lo.locate_missing(source, cache, fill)
            if undecided:
                # 멈추지는 않는다(변환 단계 fetch_hospitals.py 가 같은 캐시로 먼저 멈춘다) — 다만 알린다
                print(f"  ! {dataset}: 좌표를 정하지 못한 영업 중 사업장 {undecided}곳 — "
                      "같은 자리에 다시 연 곳이 폐업으로 잡힐 수 있다")
        found = closed_rows(source, category, located)
        print(f"  {dataset}: 폐업(근처 영업 기록 없음) {len(found)}건")
        rows.extend(found)
    with open(out_path, "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=OUT_COLUMNS)
        w.writeheader()
        w.writerows(rows)
    print(f"✓ {out_path}: {len(rows)}건")


if __name__ == "__main__":
    main()
