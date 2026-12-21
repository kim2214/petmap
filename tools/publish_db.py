#!/usr/bin/env python3
"""에셋 DB 를 원격 데이터 갱신용으로 GitHub Pages 리포에 게시한다.

사용법:
    python3 tools/publish_db.py <kim2214.github.io 리포 경로> [DB 경로] [--force]
    (DB 경로 기본값: app/src/main/assets/petmap.db)

결과 (리포 안):
    petmap/data/<identity_hash>/petmap-<기준일>.db.gz
    petmap/data/<identity_hash>/manifest.json   ← 앱이 읽는 파일

앱(PlaceDataUpdaterImpl)은 하루 한 번 자기 DB 의 identity_hash 경로의 manifest.json 을 읽고,
(기준일 dataDate, 판 번호 revision)이 자기 meta 의 (data_date, data_revision)보다 클 때만 gz 를 받아
SHA-256·장소 수를 확인한 뒤 교체한다. 날짜가 먼저고, 같은 날짜일 때만 판 번호를 본다.
→ 같은 날 고쳐서 다시 게시할 땐 날짜를 미래로 밀지 않고 판 번호만 올려(build_db.py --data-revision) 다시 만든다.
  단, 판 번호를 모르는 구버전 앱(1.12 이하)은 날짜만 보므로 같은 날짜의 새 판을 받지 않는다 — 기준일이 더 늦은
  다음 게시 때 받는다. 구버전에도 바로 보내야 하면 --data-date 를 올린다.
→ 이미 게시된 것보다 (기준일, 판 번호)가 크지 않은 DB 는 거부한다(같은 DB 재게시는 무해해 허용,
  정말 덮어써야 하면 --force).
→ 직전 gz 는 한 번 더 남겨 둔다 — GitHub Pages CDN 이 옛 매니페스트를 몇 분 캐시하므로, 바로 지우면 그 사이
  매니페스트를 받은 기기가 404 로 실패한다.
→ 스키마(identity_hash)별로 디렉터리가 나뉘므로 엔티티가 바뀐 새 데이터는 구버전 앱에 가지 않는다.

이 스크립트는 파일만 만든다. 게시는 github.io 리포에서 직접 커밋·푸시한다.
"""
import gzip
import hashlib
import json
import os
import sqlite3
import sys

sys.path.insert(0, os.path.dirname(__file__))
import build_db  # noqa: E402

DATA_DIR = os.path.join("petmap", "data")
MANIFEST = "manifest.json"


def read_db_info(db_path):
    """게시 전 검증 + 매니페스트에 쓸 값 (identity_hash, data_date, data_revision, place_count)."""
    db = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)
    try:
        check = db.execute("PRAGMA quick_check").fetchone()[0]
        if check != "ok":
            raise SystemExit(f"오류: 무결성 검사 실패 ({check})")
        identity_hash = db.execute("SELECT identity_hash FROM room_master_table WHERE id = 42").fetchone()[0]
        row = db.execute("SELECT value FROM meta WHERE key = ?", (build_db.META_KEY_DATA_DATE,)).fetchone()
        if row is None:
            raise SystemExit("오류: meta.data_date 없음 — build_db.py 로 만든 DB 인지 확인")
        data_date = row[0]
        data_revision = revision_of(
            db.execute("SELECT value FROM meta WHERE key = ?", (build_db.META_KEY_DATA_REVISION,)).fetchone())
        place_count = db.execute("SELECT COUNT(*) FROM places").fetchone()[0]
        fts_count = db.execute("SELECT COUNT(*) FROM places_fts").fetchone()[0]
    finally:
        db.close()
    if identity_hash != build_db.ROOM_IDENTITY_HASH:
        raise SystemExit(f"오류: identity_hash {identity_hash} != build_db.ROOM_IDENTITY_HASH")
    if place_count == 0 or fts_count != place_count:
        raise SystemExit(f"오류: 장소 {place_count}건 / FTS {fts_count}건 — 색인이 맞지 않음")
    return identity_hash, data_date, data_revision, place_count


def revision_of(row):
    """meta.data_revision 행 → 판 번호. 키가 없으면(리비전 도입 전 DB) 0."""
    if row is None:
        return 0
    if not str(row[0]).isdigit():
        raise SystemExit(f"오류: meta.data_revision 이 숫자가 아님 ({row[0]!r})")
    return int(row[0])


def manifest_version(manifest):
    """매니페스트 → (기준일, 판 번호). 판 번호가 없으면(리비전 도입 전 게시본) 0. 매니페스트가 없으면 None."""
    return (manifest["dataDate"], int(manifest.get("revision", 0))) if manifest else None


def gzip_file(src, dest):
    # mtime=0: 같은 DB 면 같은 gz(같은 SHA-256)가 나오게 해 불필요한 diff 를 막는다
    with open(src, "rb") as fin, open(dest, "wb") as raw:
        with gzip.GzipFile(filename="", mode="wb", fileobj=raw, mtime=0, compresslevel=9) as fout:
            while chunk := fin.read(1 << 20):
                fout.write(chunk)


def sha256_of(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while chunk := f.read(1 << 20):
            h.update(chunk)
    return h.hexdigest()


def read_manifest(out_dir):
    path = os.path.join(out_dir, MANIFEST)
    if not os.path.exists(path):
        return None
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def publish(site_repo, db_path, force=False):
    identity_hash, data_date, data_revision, place_count = read_db_info(db_path)
    out_dir = os.path.join(site_repo, DATA_DIR, identity_hash)
    os.makedirs(out_dir, exist_ok=True)
    previous = read_manifest(out_dir)

    tmp_path = os.path.join(out_dir, f"petmap-{data_date}.db.gz.tmp")
    gzip_file(db_path, tmp_path)
    sha256 = sha256_of(tmp_path)
    # 같은 기준일을 다른 내용으로 다시 게시하면(다음 판, 또는 --force) 파일명에 해시를 붙인다. 이름이 같으면 gz 가 그 자리에서 바뀌어,
    # CDN 이 캐시한 옛 매니페스트(옛 sha256)를 받은 기기가 새 gz 와 대조해 "SHA-256 불일치"로 실패한다.
    # (앱의 DataManifest 는 [A-Za-z0-9._-]+ 파일명을 받으므로 기존 설치에도 호환된다)
    redo_same_date = bool(previous) and data_date == previous["dataDate"] and sha256 != previous["sha256"]
    name = f"petmap-{data_date}-{sha256[:8]}.db.gz" if redo_same_date else f"petmap-{data_date}.db.gz"
    # 기준일은 ISO(YYYY-MM-DD)라 문자열 비교가 곧 날짜 비교다. (기준일, 판 번호) 쌍으로 비교한다
    version = (data_date, data_revision)
    # 이미 게시한 것과 같은 DB 를 다시 게시하면(게시 실패 뒤 재실행 등) 아무것도 바뀌지 않아야 한다 — 게시된 파일명을
    # 그대로 쓴다. 해시 붙은 이름으로 나간 판을 기본 이름으로 다시 쓰면, 기본 이름에 남아 있던 직전 판 gz 가 이 판의
    # 내용으로 덮여(위의 "그 자리에서 바뀜") 옛 매니페스트를 받은 기기가 SHA-256 불일치로 실패한다.
    republish = bool(previous) and version == manifest_version(previous) and sha256 == previous["sha256"]
    if republish:
        name = previous["file"]
    gz_path = os.path.join(out_dir, name)
    if previous and version <= manifest_version(previous) and not force:
        same = version == manifest_version(previous) and sha256 == previous["sha256"]
        if not same:
            os.remove(tmp_path)
            published_date, published_revision = manifest_version(previous)
            raise SystemExit(
                f"오류: 기준일 {data_date}({data_revision}판)이 게시된 {published_date}({published_revision}판)보다 "
                "새롭지 않음 — 앱이 받지 않는다. build_db.py --data-revision(같은 날짜) 이나 --data-date 를 올려 "
                "다시 만들거나, 정말 덮어쓰려면 --force"
            )
    os.replace(tmp_path, gz_path)
    manifest = {
        "dataDate": data_date,
        "file": name,
        "sha256": sha256,
        "size": os.path.getsize(gz_path),
        "placeCount": place_count,
        "revision": data_revision,
    }
    with open(os.path.join(out_dir, MANIFEST), "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
        f.write("\n")
    # 그보다 오래된 파일은 지운다 (리포가 계속 커지지 않게). 직전 매니페스트가 가리키던 gz 는 CDN 캐시 동안
    # 옛 매니페스트를 받은 기기를 위해 이번 게시까지는 남긴다.
    # 같은 DB 재게시는 "새 게시"가 아니다 — 남겨 둔 직전 gz 를 여기서 지우면 재실행만으로 유예가 사라진다.
    keep = {name}
    if previous:
        keep.add(previous["file"])
    for old in os.listdir(out_dir):
        if old.endswith(".db.gz") and old not in keep and not republish:
            os.remove(os.path.join(out_dir, old))
    return out_dir, manifest


def main():
    args = [a for a in sys.argv[1:] if a != "--force"]
    force = len(args) != len(sys.argv) - 1
    if not args:
        print(__doc__)
        sys.exit(1)
    site_repo = args[0]
    db_path = args[1] if len(args) > 1 else "app/src/main/assets/petmap.db"
    if not os.path.isdir(os.path.join(site_repo, ".git")):
        raise SystemExit(f"오류: {site_repo} 는 git 리포가 아님 (kim2214.github.io 체크아웃 경로를 지정)")
    out_dir, manifest = publish(site_repo, db_path, force=force)
    print(f"✓ {out_dir}")
    print(f"  기준일 {manifest['dataDate']} ({manifest['revision']}판) · 장소 {manifest['placeCount']:,}곳 · gz {manifest['size'] / 1e6:.1f}MB")
    print("다음: github.io 리포에서 커밋·푸시하면 설치된 앱이 하루 안에(Wi-Fi) 받아 간다.")


if __name__ == "__main__":
    main()
