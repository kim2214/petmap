#!/usr/bin/env python3
"""
장소 데이터 한 번에 갱신: 원본 내려받기 → 변환 → 폐업 목록 → DB 빌드 → 비교·검증 → (선택) 게시 파일 생성.

사용법 (리포 루트에서):
    python3 tools/refresh_data.py [--data-date=YYYY-MM-DD] [--offline] [--skip-restaurants]
                                  [--dry-run] [--force] [--publish[=<kim2214.github.io 경로>]]

    # --data-date        설정 화면 "데이터 갱신일". 생략 시 오늘
    # --offline          내려받지 않고 tools/data/ 에 있는 원본만 쓴다(변환·빌드만 다시)
    # --skip-restaurants 식약처 음식점은 기존 tools/data/restaurants.csv 를 그대로 쓴다(지오코딩 키가 없으면 자동)
    # --dry-run          에셋을 바꾸지 않고 비교 결과만 본다(빌드 결과는 tools/data/petmap.next.db 에 남는다)
    # --force            장소가 크게 줄어도(전체 2%·카테고리 5% 초과) 진행한다
    # --publish          검증까지 통과하면 publish_db.py 로 게시 파일을 만든다(기본 경로 ../kim2214.github.io).
    #                    커밋·푸시는 하지 않는다 — 끝에 나오는 명령을 직접 실행한다.

하는 일:
    1. 기본 데이터셋(한국문화정보원 반려동물·액티비티 CSV): tools/data/pet.csv·act.csv 가 없을 때만 받는다.
       공공데이터포털 파일 id 는 새 판이 나오면 바뀌므로, 새 판은 직접 받아 이 두 파일을 덮어쓴다.
    2. 인허가 동물병원·동물약국 원본을 새로 받아 hospitals.csv·pharmacies.csv·closed.csv 를 만든다.
       약국은 국립중앙의료원 약국 정보 서비스로 빈 운영시간·전화번호를 채운다(public.data.serviceKey, 없으면 받아 둔 원본).
    3. 식약처 음식점 목록을 새로 받아 새 주소만 지오코딩한다.
    4. build_db.py 로 임시 파일에 빌드(장소 id 는 지금 에셋에서 물려받는다)하고 지금 에셋과 비교한다.
       장소가 하나도 안 바뀌었으면 에셋을 건드리지 않고 끝낸다.
    5. 에셋을 교체하고 verify_db.py·tools 단위 테스트를 돌린다. 실패하면 이전 에셋으로 되돌린다.

스키마가 바뀌는 갱신은 이 스크립트 대상이 아니다 — /rebuild-db 스킬 참고.
"""
import os
import shutil
import sqlite3
import subprocess
import sys
import time
import urllib.request

sys.path.insert(0, os.path.dirname(__file__))
import fetch_hospitals as lo  # noqa: E402
import fetch_pharmacy_hours as ph  # noqa: E402
import fetch_restaurants as geo  # noqa: E402

ASSET = "app/src/main/assets/petmap.db"
DATA = "tools/data"
NEXT = os.path.join(DATA, "petmap.next.db")
DEFAULT_PAGES_REPO = "../kim2214.github.io"
# 공공데이터포털 직접 다운로드(데이터셋 15111389 / 15111393). 새 판이 올라오면 atchFileId 가 바뀐다.
PRIMARY = {
    "pet.csv": "https://www.data.go.kr/cmm/cmm/fileDownload.do?atchFileId=FILE_000000003214426&fileDetailSn=1",
    "act.csv": "https://www.data.go.kr/cmm/cmm/fileDownload.do?atchFileId=FILE_000000003000511&fileDetailSn=1",
}
MAX_TOTAL_DROP = 0.02      # 전체 장소가 이보다 많이 줄면 멈춘다
MAX_CATEGORY_DROP = 0.05   # 100곳 이상인 카테고리가 이보다 많이 줄면 멈춘다


def run(*cmd):
    print("$ " + " ".join(cmd), flush=True)
    subprocess.run([sys.executable, *cmd], check=True)


def ensure_primary(offline):
    paths = []
    for name, url in PRIMARY.items():
        path = os.path.join(DATA, name)
        if not os.path.exists(path):
            if offline:
                raise SystemExit(f"오류: {path} 없음 (--offline). 공공데이터포털에서 받아 이 이름으로 둘 것")
            print(f"다운로드: {name}")
            req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
            with urllib.request.urlopen(req, timeout=300) as resp, open(path + ".tmp", "wb") as f:
                shutil.copyfileobj(resp, f)
            os.replace(path + ".tmp", path)
        if os.path.getsize(path) < 1_000_000:
            raise SystemExit(f"오류: {path} 가 너무 작다({os.path.getsize(path)}바이트) — 다운로드 주소가 바뀐 듯. "
                             "데이터셋 페이지에서 직접 받아 덮어쓸 것")
        paths.append(path)
    return paths


def compare(old_path, new_path):
    """(추가 수, 제외 수, 내용이 바뀐 수, {카테고리: (이전, 이후)})"""
    db = sqlite3.connect(new_path)
    try:
        db.execute("ATTACH ? AS old", (old_path,))
        cols = [r[1] for r in db.execute("PRAGMA table_info(places)")]
        added = db.execute("SELECT COUNT(*) FROM places WHERE id NOT IN (SELECT id FROM old.places)").fetchone()[0]
        removed = db.execute("SELECT COUNT(*) FROM old.places WHERE id NOT IN (SELECT id FROM places)").fetchone()[0]
        same = " AND ".join(f"n.`{c}` IS o.`{c}`" for c in cols)
        changed = db.execute(
            f"SELECT COUNT(*) FROM places n JOIN old.places o USING(id) WHERE NOT ({same})").fetchone()[0]
        counts = {}
        for schema, idx in (("old", 0), ("main", 1)):
            for cat, n in db.execute(f"SELECT category, COUNT(*) FROM {schema}.places GROUP BY 1"):
                counts.setdefault(cat, [0, 0])[idx] = n
        return added, removed, changed, {c: tuple(v) for c, v in counts.items()}
    finally:
        db.close()


def shrink_problems(counts):
    out = []
    before = sum(b for b, _ in counts.values())
    after = sum(a for _, a in counts.values())
    if before and (before - after) / before > MAX_TOTAL_DROP:
        out.append(f"전체 {before:,} → {after:,}곳")
    for cat, (b, a) in sorted(counts.items()):
        if b >= 100 and (b - a) / b > MAX_CATEGORY_DROP:
            out.append(f"{cat} {b:,} → {a:,}곳")
    return out


def main():
    flags = [a for a in sys.argv[1:] if a.startswith("--")]
    opts = dict(a.split("=", 1) if "=" in a else (a, "") for a in flags)
    unknown = set(opts) - {"--data-date", "--offline", "--skip-restaurants", "--dry-run", "--force", "--publish"}
    if unknown or len(flags) != len(sys.argv) - 1:
        raise SystemExit(__doc__)
    if not os.path.exists(ASSET):
        raise SystemExit("오류: 리포 루트에서 실행할 것 (app/src/main/assets/petmap.db 없음)")
    data_date = opts.get("--data-date") or time.strftime("%Y-%m-%d")
    offline = "--offline" in opts
    os.makedirs(DATA, exist_ok=True)

    pet, act = ensure_primary(offline)

    sources = {d: os.path.join(DATA, f"{d}_source.csv") for d in lo.DATASETS}
    for dataset, src in sources.items():
        if not offline:
            print(f"다운로드: 인허가 {dataset}")
            lo.download(src + ".tmp", dataset)
            os.replace(src + ".tmp", src)
        run("tools/fetch_hospitals.py", f"--dataset={dataset}", f"--csv={src}")
    # 인허가 원본에는 운영시간이 없다 — 약국 정보 서비스로 운영시간·전화번호를 채운다
    pharmacy_info = os.path.join(DATA, ph.INFO_NAME)
    if not offline and ph.has_service_key():
        run("tools/fetch_pharmacy_hours.py")
    elif os.path.exists(pharmacy_info):
        run("tools/fetch_pharmacy_hours.py", f"--csv={pharmacy_info}")
    else:
        print(f"약국 운영시간: 서비스 키({ph.KEY_PROP})도 받아 둔 {pharmacy_info} 도 없어 건너뜀")

    run("tools/fetch_closures.py", f"--hospitals={sources['animal_hospitals']}",
        f"--pharmacies={sources['animal_pharmacies']}")

    restaurants = os.path.join(DATA, "restaurants.csv")
    if "--skip-restaurants" in opts or offline or not geo.has_geocoding_key():
        if not os.path.exists(restaurants):
            raise SystemExit(f"오류: {restaurants} 없음 — 지오코딩 키를 넣고 --skip-restaurants 없이 실행할 것")
        print(f"음식점: 기존 {restaurants} 사용")
    else:
        run("tools/fetch_restaurants.py")

    run("tools/build_db.py", f"--data-date={data_date}", f"--closed={os.path.join(DATA, 'closed.csv')}",
        f"--previous={ASSET}", pet, act, restaurants,
        os.path.join(DATA, "hospitals.csv"), os.path.join(DATA, "pharmacies.csv"), NEXT)

    added, removed, changed, counts = compare(ASSET, NEXT)
    print(f"\n비교(지금 에셋 → 새 빌드): 추가 {added:,} · 제외 {removed:,} · 내용 변경 {changed:,}")
    for cat, (b, a) in sorted(counts.items(), key=lambda kv: -kv[1][1]):
        if a != b:
            print(f"  {cat}: {b:,} → {a:,} ({a - b:+,})")
    if not (added or removed or changed):
        os.remove(NEXT)
        print("✓ 장소 데이터 변화 없음 — 에셋을 그대로 둔다")
        return
    problems = shrink_problems(counts)
    if problems and "--force" not in opts:
        raise SystemExit("중단: 장소가 크게 줄었다 — " + ", ".join(problems) +
                         f"\n  원본을 확인하고, 맞다면 --force 로 다시 실행 (빌드 결과: {NEXT})")
    if "--dry-run" in opts:
        print(f"(--dry-run) 에셋은 그대로. 빌드 결과: {NEXT}")
        return

    backup = os.path.join(DATA, "petmap.prev.db")
    shutil.copy2(ASSET, backup)
    os.replace(NEXT, ASSET)
    try:
        run("tools/verify_db.py")
        run("-m", "unittest", "discover", "-s", "tools", "-p", "test_*.py")
    except subprocess.CalledProcessError:
        shutil.copy2(backup, ASSET)
        raise SystemExit("중단: 검증 실패 — 에셋을 이전 상태로 되돌렸다")
    os.remove(backup)
    print(f"\n✓ {ASSET} 갱신 (기준일 {data_date})")

    commit = f'git add {ASSET} && git commit -m "장소 데이터 {data_date}"'
    if "--publish" in opts:
        repo = opts["--publish"] or DEFAULT_PAGES_REPO
        run("tools/publish_db.py", repo)
        print("\n남은 일 (직접 실행):")
        print(f"  {commit} && git push")
        print(f'  cd {repo} && git add petmap/data && git commit -m "펫맵 장소 데이터 {data_date}" && git push')
    else:
        print("\n남은 일: 기기에서 확인한 뒤")
        print(f"  {commit}")
        print(f"  python3 tools/publish_db.py {DEFAULT_PAGES_REPO}   # 기존 설치에 전달하려면 (또는 --publish 로 다시 실행)")


if __name__ == "__main__":
    main()
