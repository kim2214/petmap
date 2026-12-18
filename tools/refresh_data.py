#!/usr/bin/env python3
"""
장소 데이터 한 번에 갱신: 원본 내려받기 → 변환 → 폐업 목록 → DB 빌드 → 비교·검증 → (선택) 게시 파일 생성.

사용법 (리포 루트에서):
    python3 tools/refresh_data.py [--data-date=YYYY-MM-DD] [--offline] [--skip-restaurants]
                                  [--dry-run] [--force] [--publish[=<kim2214.github.io 경로>]]

    # --data-date        설정 화면 "데이터 갱신일". 생략 시 오늘(게시본·에셋이 이미 더 늦은 날짜면 그 날짜).
    #                    그 날짜로 이미 게시했거나 빌드했으면 날짜는 두고 판 번호(meta.data_revision)를 올린다 —
    #                    앱은 (기준일, 판 번호)가 더 클 때만 받는다. 단 판 번호를 모르는 구버전 앱(1.12 이하)은
    #                    날짜만 보므로, 구버전에도 바로 보내려면 게시본보다 늦은 날짜를 직접 준다.
    #                    직접 준 날짜가 게시본·에셋보다 이르면 중단.
    # --offline          내려받지 않고 tools/data/ 에 있는 원본·좌표 캐시만 쓴다(변환·빌드만 다시)
    # --skip-restaurants 식약처 음식점은 기존 tools/data/restaurants.csv 를 그대로 쓴다(지오코딩 키가 없으면 자동)
    # --dry-run          에셋을 바꾸지 않고 비교 결과만 본다(빌드 결과는 tools/data/petmap.next.db 에 남는다)
    # --force            아래 안전장치에 걸려도 진행한다: 장소가 크게 줄었다(전체 2%·카테고리 5% 초과) /
    #                    전화·운영시간 같은 항목이 한 카테고리에서 5% 넘게 비었다 / 인허가 원본이 직전보다
    #                    2% 넘게 줄었다 / 약국 운영시간 보강을 건너뛴다 / 좌표를 못 정한 곳이 남았다
    #                    (지오코딩 일시 오류, 또는 지오코딩 키가 없는데 좌표 캐시에도 없는 주소)
    # --publish          검증까지 통과하면 publish_db.py 로 게시 파일을 만든다(기본 경로 ../kim2214.github.io).
    #                    커밋·푸시는 하지 않는다 — 끝에 나오는 명령을 직접 실행한다.

하는 일:
    1. 기본 데이터셋(한국문화정보원 반려동물·액티비티 CSV): tools/data/pet.csv·act.csv 가 없을 때만 받는다.
       공공데이터포털 파일 id 는 새 판이 나오면 바뀌므로, 새 판은 직접 받아 이 두 파일을 덮어쓴다.
    2. 인허가 동물병원·동물약국 원본을 새로 받아 hospitals.csv·pharmacies.csv·closed.csv 를 만든다.
       받은 원본에 필요한 열이 없거나 직전 원본보다 행이 크게 줄었으면(잘린 다운로드) 쓰지 않고 멈춘다.
       약국은 국립중앙의료원 약국 정보 서비스로 빈 운영시간·전화번호를 채운다(public.data.serviceKey, 없으면 받아 둔 원본).
    3. 식약처 음식점 목록을 새로 받아 새 주소만 지오코딩한다.
    4. build_db.py 로 임시 파일에 빌드(장소 id 는 지금 에셋에서 물려받는다)하고 지금 에셋과 비교한다.
       장소가 하나도 안 바뀌었으면 에셋을 건드리지 않고 끝낸다.
    5. 새 빌드를 verify_db.py 로 검증한 뒤에 에셋을 교체하고 tools 단위 테스트를 돌린다.
       검증에 실패하면 에셋은 건드리지 않고, 교체 뒤에 실패하거나 중단(Ctrl-C)되면 이전 에셋으로 되돌린다.

스키마가 바뀌는 갱신은 이 스크립트 대상이 아니다 — /rebuild-db 스킬 참고.
"""
import datetime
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
import publish_db as pub  # noqa: E402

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
MAX_FIELD_DROP = 0.05      # 한 카테고리에서 100곳 이상 채워져 있던 항목(전화·운영시간 …)이 이보다 많이 비면 멈춘다
MAX_SOURCE_DROP = 0.02     # 인허가 원본 행 수가 직전 원본보다 이만큼 넘게 줄면 잘린 다운로드로 본다
# 인허가 원본에서 변환·폐업 판정이 읽는 열. 이름이 바뀌면 r.get 이 조용히 빈 값을 돌려주므로 미리 확인한다.
SOURCE_HEADERS = ("관리번호", "사업장명", "영업상태명", "폐업일자", "도로명주소", "지번주소", "전화번호",
                  "좌표정보(X)", "좌표정보(Y)", "최종수정시점")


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


def meta_version(db_path):
    """DB 의 (기준일, 판 번호). 판 번호 키가 없으면(리비전 도입 전 DB) 0, 기준일이 없으면 None."""
    db = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)
    try:
        meta = dict(db.execute("SELECT key, value FROM meta").fetchall())
    finally:
        db.close()
    date = meta.get(pub.build_db.META_KEY_DATA_DATE)
    if date is None:
        return None
    revision = meta.get(pub.build_db.META_KEY_DATA_REVISION)
    return date, pub.revision_of(None if revision is None else (revision,))


def published_version(site_repo):
    """로컬 github.io 체크아웃의 매니페스트 (기준일, 판 번호). 체크아웃이나 게시본이 없으면 None."""
    manifest = pub.read_manifest(os.path.join(site_repo, pub.DATA_DIR, pub.build_db.ROOM_IDENTITY_HASH))
    return pub.manifest_version(manifest)


def describe(version):
    if not version:
        return "없음"
    return f"{version[0]}({version[1]}판)" if version[1] else version[0]  # 판 번호 0 = 리비전 도입 전


def resolve_data_version(requested, today, asset, published):
    """이번 빌드의 기준일과 판 번호를 정한다. → (기준일, 판 번호, 알림 문구 | None)

    asset·published 는 (기준일, 판 번호) 또는 None. 앱은 매니페스트의 (기준일, 판 번호)가 자기 것보다 **클 때만**
    받으므로 게시본보다 커야 하고, 새 설치가 원격의 옛 데이터로 덮이지 않도록 지금 에셋보다도 커야 한다.
    날짜는 ISO 라 문자열 비교가 곧 날짜 비교다.

    기준일은 오늘(직접 줬으면 그 날짜)이되 뒤로는 가지 않는다 — 게시본·에셋이 이미 더 늦은 날짜면 그 날짜에 머문다.
    그 날짜를 이미 썼으면 날짜를 미래로 밀지 않고 판 번호만 올린다. 판 번호를 모르는 구버전 앱(1.12 이하)은
    날짜만 보므로 그 판을 건너뛰고 기준일이 더 늦은 다음 게시 때 받는다 → 그때는 알림 문구로 알린다.
    """
    latest = max((v for v in (asset, published) if v), default=None)
    if requested:
        try:
            datetime.date.fromisoformat(requested)
        except ValueError:
            raise SystemExit(f"오류: --data-date={requested} — YYYY-MM-DD 형식이어야 한다")
        if latest and requested < latest[0]:
            raise SystemExit(
                f"오류: --data-date={requested} — 지금 에셋 {describe(asset)}, 게시본 {describe(published)}. "
                f"{latest[0]} 이후여야 설치된 앱이 받는다 (--data-date 를 생략하면 알아서 맞춘다)")
    date = requested or max(today, latest[0] if latest else "")
    if not latest or date > latest[0]:
        return date, 1, None
    revision = latest[1] + 1
    notes = []
    if date > today:
        notes.append(f"기준일을 오늘({today}) 대신 {date} 로 한다 — 지금 에셋 {describe(asset)}, "
                     f"게시본 {describe(published)} 보다 뒤로 갈 수 없다")
    if published and date == published[0]:
        next_day = (datetime.date.fromisoformat(date) + datetime.timedelta(days=1)).isoformat()
        notes.append(f"기준일 {date} 은 이미 게시했다 → 날짜는 두고 {revision}판으로 만든다. 판 번호를 모르는 구버전 앱"
                     f"(1.12 이하)은 기준일이 더 늦은 다음 게시 때 받는다 (구버전에도 바로 보내려면 --data-date={next_day})")
    return date, revision, "\n  ".join(notes) or None


def source_problem(new_path, old_path):
    """새로 받은 인허가 원본을 써도 되는지 본다. → (문제 문구 | None, --force 로 넘길 수 있는지)"""
    rows = lo.read_source(new_path)
    missing = [h for h in SOURCE_HEADERS if not rows or h not in rows[0]]
    if missing:
        return f"필요한 열이 없다({', '.join(missing)}) — 원본 형식이 바뀐 듯", False
    if os.path.exists(old_path):
        before = len(lo.read_source(old_path))
        if before and (before - len(rows)) / before > MAX_SOURCE_DROP:
            return f"행이 {before:,} → {len(rows):,}건으로 줄었다 — 다운로드가 잘린 듯", True
    return None, False


def compare(old_path, new_path):
    """(추가 수, 제외 수, 내용이 바뀐 수, {카테고리: (이전, 이후)}, {(카테고리, 열): (이전, 이후) 채워진 수})"""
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
        # 열별로 값이 채워진 장소 수 — 장소 수는 그대로인데 전화·운영시간만 통째로 비는 손상을 잡는다
        filled_cols = [c for c in cols if c not in ("id", "category")]
        sums = ", ".join(f"SUM(`{c}` IS NOT NULL AND `{c}` != '')" for c in filled_cols)
        filled = {}
        for schema, idx in (("old", 0), ("main", 1)):
            for cat, *ns in db.execute(f"SELECT category, {sums} FROM {schema}.places GROUP BY 1"):
                for col, n in zip(filled_cols, ns):
                    filled.setdefault((cat, col), [0, 0])[idx] = n
        return (added, removed, changed, {c: tuple(v) for c, v in counts.items()},
                {k: tuple(v) for k, v in filled.items()})
    finally:
        db.close()


def shrink_problems(counts, removed=0, filled=None):
    out = []
    before = sum(b for b, _ in counts.values())
    after = sum(a for _, a in counts.values())
    if before and (before - after) / before > MAX_TOTAL_DROP:
        out.append(f"전체 {before:,} → {after:,}곳")
    for cat, (b, a) in sorted(counts.items()):
        if b >= 100 and (b - a) / b > MAX_CATEGORY_DROP:
            out.append(f"{cat} {b:,} → {a:,}곳")
    # 줄어든 만큼 새로 들어와 개수는 비슷해도, 있던 장소가 대거 빠졌으면 id 승계나 원본이 어긋난 것이다
    if before and removed / before > MAX_TOTAL_DROP:
        out.append(f"기존 장소 {removed:,}곳 제외(전체의 {removed / before:.1%})")
    for (cat, col), (b, a) in sorted((filled or {}).items()):
        if b >= 100 and (b - a) / b > MAX_FIELD_DROP:
            out.append(f"{cat} 의 {col} 채워진 곳 {b:,} → {a:,}")
    return out


def install(new_path, asset, backup, verify, check):
    """검증한 새 빌드로 에셋을 교체한다. verify(경로)·check() 는 실패하면 예외를 던진다.

    verify 는 교체 **전에** 새 빌드에 돌린다 — 실패하면 에셋은 그대로고 새 빌드도 조사할 수 있게 남는다.
    교체 뒤의 check 가 실패하거나 중단되면(Ctrl-C 포함) 이전 에셋으로 되돌리고, 새 빌드는 new_path 로 돌려놓는다.
    """
    verify(new_path)
    shutil.copy2(asset, backup)
    os.replace(new_path, asset)
    try:
        check()
    except BaseException:
        os.replace(asset, new_path)
        os.replace(backup, asset)
        raise
    os.remove(backup)


def main():
    flags = [a for a in sys.argv[1:] if a.startswith("--")]
    opts = dict(a.split("=", 1) if "=" in a else (a, "") for a in flags)
    unknown = set(opts) - {"--data-date", "--offline", "--skip-restaurants", "--dry-run", "--force", "--publish"}
    if unknown or len(flags) != len(sys.argv) - 1:
        raise SystemExit(__doc__)
    if not os.path.exists(ASSET):
        raise SystemExit("오류: 리포 루트에서 실행할 것 (app/src/main/assets/petmap.db 없음)")
    offline = "--offline" in opts
    force = "--force" in opts
    pages_repo = opts.get("--publish") or DEFAULT_PAGES_REPO
    asset_version, published = meta_version(ASSET), published_version(pages_repo)
    if published is None:
        print(f"(게시본 기준일을 알 수 없음 — {pages_repo} 에 매니페스트 없음. 지금 에셋 기준일만 본다)")
    data_date, data_revision, note = resolve_data_version(
        opts.get("--data-date"), time.strftime("%Y-%m-%d"), asset_version, published)
    label = data_date + (f" {data_revision}판" if data_revision > 1 else "")
    if note:
        print("! " + note)
    os.makedirs(DATA, exist_ok=True)

    pet, act = ensure_primary(offline)

    sources = {d: os.path.join(DATA, f"{d}_source.csv") for d in lo.DATASETS}
    for dataset, src in sources.items():
        if not offline:
            print(f"다운로드: 인허가 {dataset}")
            lo.download(src + ".tmp", dataset)
            problem, forceable = source_problem(src + ".tmp", src)
            if problem and not (forceable and force):
                raise SystemExit(f"중단: 인허가 {dataset} 원본 — {problem}\n  받은 파일: {src}.tmp (직전 원본은 그대로)"
                                 + ("\n  맞다면 --force 로 다시 실행" if forceable else ""))
            os.replace(src + ".tmp", src)
        # --offline 은 좌표 캐시만 쓴다(없는 주소를 새로 묻지 않는다)
        # 좌표를 못 정한 곳(지오코딩 일시 오류, 키가 없는데 캐시에도 없는 주소)이 있으면 변환 단계가 멈춘다
        # (--force 면 빼고 진행). 키가 없어도 캐시에 있는 좌표는 쓴다.
        run("tools/fetch_hospitals.py", f"--dataset={dataset}", f"--csv={src}",
            *(["--cache-only"] if offline else []), *([geo.ALLOW_TRANSIENT] if force else []))
    # 인허가 원본에는 운영시간이 없다 — 약국 정보 서비스로 운영시간·전화번호를 채운다
    pharmacy_info = os.path.join(DATA, ph.INFO_NAME)
    if not offline and ph.has_service_key():
        run("tools/fetch_pharmacy_hours.py")
    elif os.path.exists(pharmacy_info):
        run("tools/fetch_pharmacy_hours.py", f"--csv={pharmacy_info}")
    elif force:
        print(f"! 약국 운영시간: 서비스 키({ph.KEY_PROP})도 받아 둔 {pharmacy_info} 도 없어 건너뜀 (--force)")
    else:
        raise SystemExit(f"중단: 약국 운영시간을 채울 수 없다 — 서비스 키({ph.KEY_PROP})도 받아 둔 {pharmacy_info} 도 없음.\n"
                         "  이대로 빌드하면 약국 수천 곳의 운영시간·전화번호가 빈다. 키를 넣거나, 알고 진행하려면 --force")

    run("tools/fetch_closures.py", f"--hospitals={sources['animal_hospitals']}",
        f"--pharmacies={sources['animal_pharmacies']}", *(["--cache-only"] if offline else []))

    restaurants = os.path.join(DATA, "restaurants.csv")
    if "--skip-restaurants" in opts or offline or not geo.has_geocoding_key():
        if not os.path.exists(restaurants):
            raise SystemExit(f"오류: {restaurants} 없음 — 지오코딩 키를 넣고 --skip-restaurants 없이 실행할 것")
        print(f"음식점: 기존 {restaurants} 사용")
    else:
        run("tools/fetch_restaurants.py", *([geo.ALLOW_TRANSIENT] if force else []))

    run("tools/build_db.py", f"--data-date={data_date}", f"--data-revision={data_revision}", f"--closed={os.path.join(DATA, 'closed.csv')}",
        f"--previous={ASSET}", pet, act, restaurants,
        os.path.join(DATA, "hospitals.csv"), os.path.join(DATA, "pharmacies.csv"), NEXT)

    added, removed, changed, counts, filled = compare(ASSET, NEXT)
    print(f"\n비교(지금 에셋 → 새 빌드): 추가 {added:,} · 제외 {removed:,} · 내용 변경 {changed:,}")
    for cat, (b, a) in sorted(counts.items(), key=lambda kv: -kv[1][1]):
        if a != b:
            print(f"  {cat}: {b:,} → {a:,} ({a - b:+,})")
    if not (added or removed or changed):
        os.remove(NEXT)
        print("✓ 장소 데이터 변화 없음 — 에셋을 그대로 둔다")
        return
    problems = shrink_problems(counts, removed, filled)
    if problems and not force:
        raise SystemExit("중단: 장소나 항목이 크게 줄었다 — " + ", ".join(problems) +
                         f"\n  원본을 확인하고, 맞다면 --force 로 다시 실행 (빌드 결과: {NEXT})")
    if "--dry-run" in opts:
        print(f"(--dry-run) 에셋은 그대로. 빌드 결과: {NEXT}")
        return

    try:
        install(NEXT, ASSET, os.path.join(DATA, "petmap.prev.db"),
                verify=lambda path: run("tools/verify_db.py", path),
                check=lambda: run("-m", "unittest", "discover", "-s", "tools", "-p", "test_*.py"))
    except subprocess.CalledProcessError:
        raise SystemExit(f"중단: 검증 실패 — 에셋은 이전 상태다 (빌드 결과: {NEXT})")
    print(f"\n✓ {ASSET} 갱신 (기준일 {label})")

    commit = f'git add {ASSET} && git commit -m "장소 데이터 {label}"'
    if "--publish" in opts:
        repo = pages_repo
        try:
            run("tools/publish_db.py", repo)
        except subprocess.CalledProcessError:
            raise SystemExit(f"중단: 게시 파일을 만들지 못했다 — 에셋은 이미 갱신됐다(기준일 {label}).\n"
                             f"  위 오류를 해결한 뒤 python3 tools/publish_db.py {repo} 만 다시 실행하면 된다")
        print("\n남은 일 (직접 실행):")
        print(f"  {commit} && git push")
        print(f'  cd {repo} && git add petmap/data && git commit -m "펫맵 장소 데이터 {label}" && git push')
    else:
        print("\n남은 일: 기기에서 확인한 뒤")
        print(f"  {commit}")
        print(f"  python3 tools/publish_db.py {DEFAULT_PAGES_REPO}   # 기존 설치에 전달하려면 (또는 --publish 로 다시 실행)")


if __name__ == "__main__":
    main()
