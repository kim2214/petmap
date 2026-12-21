#!/usr/bin/env python3
"""refresh_data.py 테스트: python3 -m unittest tools/test_refresh_data.py"""
import csv
import json
import os
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(__file__))
import build_db as b  # noqa: E402
import fetch_pharmacy_hours as ph  # noqa: E402
import refresh_data as r  # noqa: E402


def make_db(path, places, data_date="2026-12-01", data_revision=None):
    """places: [(id, category, phone, operatingTime)]"""
    db = sqlite3.connect(path)
    for ddl in b.DDL:
        db.execute(ddl)
    db.execute("INSERT INTO room_master_table (id, identity_hash) VALUES (42, ?)", (b.ROOM_IDENTITY_HASH,))
    for pid, category, phone, hours in places:
        db.execute(
            "INSERT INTO places VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            (pid, f"장소{pid}", category, "서울특별시 중구 1", "", 37.5, 127.0,
             phone, hours, None, None, None, None, None, None, None, None, None, None, None, f"장소{pid}"),
        )
    db.execute("INSERT INTO meta (`key`, `value`) VALUES (?, ?)", (b.META_KEY_DATA_DATE, data_date))
    if data_revision is not None:
        db.execute("INSERT INTO meta (`key`, `value`) VALUES (?, ?)", (b.META_KEY_DATA_REVISION, str(data_revision)))
    db.commit()
    db.close()


def pharmacies(n, filled, prefix="p"):
    """약국 n곳 — 앞의 filled 곳만 전화·운영시간이 있다"""
    return [(f"{prefix}{i}", "PHARMACY", "02-000-0000" if i < filled else None,
             "매일 09:00~18:00" if i < filled else None) for i in range(n)]


class ResolveDataVersionTest(unittest.TestCase):
    def test_today_first_revision_when_later_than_everything(self):
        self.assertEqual(("2026-12-20", 1, None),
                         r.resolve_data_version(None, "2026-12-20", ("2026-12-15", 0), ("2026-12-15", 0)))

    def test_same_day_republish_keeps_date_and_bumps_revision(self):
        # 오늘 이미 게시했다 → 날짜를 내일로 밀지 않고 2판
        date, revision, note = r.resolve_data_version(None, "2026-12-14", ("2026-12-14", 1), ("2026-12-14", 1))
        self.assertEqual(("2026-12-14", 2), (date, revision))
        # 구버전 앱은 이 판을 건너뛴다는 것과, 바로 보내는 방법을 알린다
        self.assertIn("구버전", note)
        self.assertIn("--data-date=2026-12-15", note)

    def test_third_revision_same_day(self):
        self.assertEqual(("2026-12-14", 3),
                         r.resolve_data_version(None, "2026-12-14", ("2026-12-14", 2), ("2026-12-14", 2))[:2])

    def test_published_before_revisions_existed_counts_as_zero(self):
        # 리비전 도입 전 게시본(판 번호 없음 = 0)과 같은 날짜 → 1판
        self.assertEqual(("2026-12-14", 1),
                         r.resolve_data_version(None, "2026-12-14", ("2026-12-14", 0), ("2026-12-14", 0))[:2])

    def test_published_date_ahead_of_today_is_not_pushed_further(self):
        # 예전에 날짜를 밀어 둬 게시본이 오늘보다 앞서 있다 → 뒤로는 못 가지만 더 밀지도 않는다
        date, revision, note = r.resolve_data_version(None, "2026-12-15", ("2026-12-16", 0), ("2026-12-16", 0))
        self.assertEqual(("2026-12-16", 1), (date, revision))
        self.assertIn("오늘(2026-12-15) 대신 2026-12-16", note)
        self.assertIn("--data-date=2026-12-17", note)

    def test_next_day_starts_again_from_first_revision(self):
        self.assertEqual(("2026-12-15", 1, None),
                         r.resolve_data_version(None, "2026-12-15", ("2026-12-14", 4), ("2026-12-14", 4)))

    def test_unpublished_asset_rebuilt_same_day_bumps_quietly(self):
        # 아직 게시하지 않은 에셋을 같은 날 다시 빌드 — 판 번호만 오르고 구버전 안내는 없다
        self.assertEqual(("2026-12-14", 2, None),
                         r.resolve_data_version(None, "2026-12-14", ("2026-12-14", 1), ("2026-12-10", 1)))

    def test_asset_ahead_of_published_uses_asset_revision(self):
        # 에셋이 게시본과 같은 날짜의 더 높은 판(게시 전에 한 번 더 빌드) → 그 다음 판
        self.assertEqual(("2026-12-14", 4),
                         r.resolve_data_version(None, "2026-12-14", ("2026-12-14", 3), ("2026-12-14", 1))[:2])

    def test_default_never_earlier_than_asset(self):
        date, revision, note = r.resolve_data_version(None, "2026-12-14", ("2026-12-15", 1), None)
        self.assertEqual(("2026-12-15", 2), (date, revision))
        self.assertNotIn("구버전", note)

    def test_no_published_manifest(self):
        self.assertEqual(("2026-12-14", 1, None), r.resolve_data_version(None, "2026-12-14", ("2026-12-01", 0), None))

    def test_nothing_known(self):
        self.assertEqual(("2026-12-14", 1, None), r.resolve_data_version(None, "2026-12-14", None, None))

    def test_explicit_date_after_published_reaches_old_apps(self):
        # 구버전에도 바로 보내려고 날짜를 직접 올린 경우 → 그 날짜의 1판, 안내 없음
        self.assertEqual(("2026-12-15", 1, None),
                         r.resolve_data_version("2026-12-15", "2026-12-14", ("2026-12-14", 2), ("2026-12-14", 2)))

    def test_explicit_date_equal_to_published_is_a_new_revision(self):
        date, revision, note = r.resolve_data_version("2026-12-15", "2026-12-14", ("2026-12-15", 1), ("2026-12-15", 1))
        self.assertEqual(("2026-12-15", 2), (date, revision))
        self.assertIn("구버전", note)

    def test_explicit_date_earlier_than_published_stops_before_building(self):
        with self.assertRaises(SystemExit) as e:
            r.resolve_data_version("2026-12-14", "2026-12-14", ("2026-12-15", 1), ("2026-12-15", 1))
        self.assertIn("2026-12-15", str(e.exception))

    def test_explicit_date_earlier_than_asset_stops(self):
        with self.assertRaises(SystemExit):
            r.resolve_data_version("2026-12-10", "2026-12-14", ("2026-12-12", 1), None)

    def test_malformed_date(self):
        with self.assertRaises(SystemExit):
            r.resolve_data_version("12/18", "2026-12-14", None, None)


class PublishedVersionTest(unittest.TestCase):
    def _write(self, repo, manifest):
        out = os.path.join(repo, "petmap", "data", b.ROOM_IDENTITY_HASH)
        os.makedirs(out, exist_ok=True)
        with open(os.path.join(out, "manifest.json"), "w", encoding="utf-8") as f:
            json.dump(manifest, f)

    def test_reads_manifest_of_current_schema(self):
        with tempfile.TemporaryDirectory() as repo:
            self.assertIsNone(r.published_version(repo))
            # 리비전 도입 전 게시본에는 revision 이 없다 → 0
            self._write(repo, {"dataDate": "2026-12-15"})
            self.assertEqual(("2026-12-15", 0), r.published_version(repo))
            self._write(repo, {"dataDate": "2026-12-15", "revision": 2})
            self.assertEqual(("2026-12-15", 2), r.published_version(repo))

    def test_missing_checkout(self):
        self.assertIsNone(r.published_version("/nonexistent/kim2214.github.io"))


class MetaVersionTest(unittest.TestCase):
    def test_reads_date_and_revision(self):
        with tempfile.TemporaryDirectory() as tmp:
            old, new = os.path.join(tmp, "old.db"), os.path.join(tmp, "new.db")
            make_db(old, [])
            self.assertEqual(("2026-12-01", 0), r.meta_version(old))
            make_db(new, [], data_revision=3)
            self.assertEqual(("2026-12-01", 3), r.meta_version(new))


class GuardTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.old = os.path.join(self.tmp.name, "old.db")
        self.new = os.path.join(self.tmp.name, "new.db")

    def problems(self):
        added, removed, changed, counts, filled = r.compare(self.old, self.new)
        return r.shrink_problems(counts, removed, filled)

    def test_identical_data_has_no_problems(self):
        make_db(self.old, pharmacies(200, 150))
        make_db(self.new, pharmacies(200, 150))
        self.assertEqual((0, 0, 0), r.compare(self.old, self.new)[:3])
        self.assertEqual([], self.problems())

    def test_emptied_hours_and_phones_are_caught_even_when_counts_match(self):
        # 약국 보강을 건너뛴 빌드: 장소 수는 같고 운영시간·전화만 통째로 빈다
        make_db(self.old, pharmacies(200, 150))
        make_db(self.new, pharmacies(200, 0))
        added, removed, changed, counts, _ = r.compare(self.old, self.new)
        self.assertEqual((0, 0, 150), (added, removed, changed))
        self.assertEqual([], r.shrink_problems(counts))  # 개수만 보면 통과한다
        found = self.problems()
        self.assertTrue(any("PHARMACY" in p and "operatingTime" in p for p in found), found)
        self.assertTrue(any("PHARMACY" in p and "phone" in p for p in found), found)

    def test_small_field_cleanup_passes(self):
        make_db(self.old, pharmacies(200, 150))
        make_db(self.new, pharmacies(200, 145))  # 3% — 자리 채움 번호 정리 같은 정상 변화
        self.assertEqual([], self.problems())

    def test_sparse_field_is_not_judged(self):
        make_db(self.old, pharmacies(200, 50))   # 채워진 곳이 100 미만이면 비율이 의미 없다
        make_db(self.new, pharmacies(200, 0))
        self.assertEqual([], self.problems())

    def test_mass_replacement_is_caught_even_when_counts_match(self):
        # 같은 수가 빠지고 들어오면 개수는 그대로다 — id 승계가 끊겼거나 원본이 어긋난 경우
        make_db(self.old, pharmacies(200, 150))
        make_db(self.new, pharmacies(180, 150) + pharmacies(20, 0, prefix="q"))
        found = self.problems()
        self.assertTrue(any("20곳 제외" in p for p in found), found)

    def test_category_shrink_still_caught(self):
        make_db(self.old, pharmacies(200, 0))
        make_db(self.new, pharmacies(180, 0))
        self.assertTrue(any(p.startswith("PHARMACY 200") for p in self.problems()))


class SourceProblemTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)

    def write(self, name, rows, headers=r.SOURCE_HEADERS):
        path = os.path.join(self.tmp.name, name)
        with open(path, "w", encoding="cp949", newline="") as f:
            w = csv.writer(f)
            w.writerow(headers)
            w.writerows([[f"v{i}"] * len(headers) for i in range(rows)])
        return path

    def test_same_or_grown_source_is_fine(self):
        old = self.write("old.csv", 1000)
        self.assertEqual((None, False), r.source_problem(self.write("new.csv", 1010), old))
        self.assertEqual((None, False), r.source_problem(self.write("new2.csv", 990), old))  # 1% 감소는 허용

    def test_first_download_has_nothing_to_compare(self):
        self.assertEqual((None, False), r.source_problem(self.write("new.csv", 10), os.path.join(self.tmp.name, "none.csv")))

    def test_truncated_download(self):
        problem, forceable = r.source_problem(self.write("new.csv", 960), self.write("old.csv", 1000))
        self.assertIn("1,000 → 960", problem)
        self.assertTrue(forceable)

    def test_renamed_column_cannot_be_forced(self):
        headers = [h if h != "전화번호" else "소재지전화" for h in r.SOURCE_HEADERS]
        problem, forceable = r.source_problem(self.write("new.csv", 1000, headers), self.write("old.csv", 1000))
        self.assertIn("전화번호", problem)
        self.assertFalse(forceable)

    def test_empty_file(self):
        problem, forceable = r.source_problem(self.write("new.csv", 0, headers=[]), self.write("old.csv", 1000))
        self.assertIsNotNone(problem)
        self.assertFalse(forceable)


class InstallTest(unittest.TestCase):
    """에셋 교체: 검증은 교체 전에, 교체 뒤 실패·중단은 이전 에셋으로 복구."""

    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.asset, self.new, self.backup = (os.path.join(self.dir.name, n) for n in ("asset.db", "next.db", "prev.db"))
        for path, text in ((self.asset, "old"), (self.new, "new")):
            with open(path, "w") as f:
                f.write(text)

    def tearDown(self):
        self.dir.cleanup()

    def read(self, path):
        with open(path) as f:
            return f.read()

    def test_success_replaces_asset_and_cleans_up(self):
        verified = []
        r.install(self.new, self.asset, self.backup, verify=verified.append, check=lambda: None)
        self.assertEqual(verified, [self.new])  # 교체 전의 새 빌드를 검증한다
        self.assertEqual(self.read(self.asset), "new")
        self.assertFalse(os.path.exists(self.new) or os.path.exists(self.backup))

    def test_failed_verification_leaves_asset_untouched(self):
        def verify(path):
            self.assertEqual(self.read(self.asset), "old")  # 검증 시점에 에셋은 아직 그대로
            raise RuntimeError("스키마 불일치")
        with self.assertRaises(RuntimeError):
            r.install(self.new, self.asset, self.backup, verify=verify, check=lambda: None)
        self.assertEqual(self.read(self.asset), "old")
        self.assertEqual(self.read(self.new), "new")  # 실패한 빌드는 조사할 수 있게 남는다
        self.assertFalse(os.path.exists(self.backup))

    def test_failure_or_interrupt_after_replacing_restores_asset(self):
        for error in (RuntimeError("테스트 실패"), KeyboardInterrupt()):
            def check():
                raise error
            with self.assertRaises(type(error)):
                r.install(self.new, self.asset, self.backup, verify=lambda path: None, check=check)
            self.assertEqual(self.read(self.asset), "old")
            self.assertEqual(self.read(self.new), "new")
            self.assertFalse(os.path.exists(self.backup))


class MainTest(unittest.TestCase):
    """main() 의 흐름: 하위 스크립트(run)는 가짜로 바꾸고, 어떤 순서·인자로 부르고 에셋을 언제 건드리는지 본다."""

    OLD = [("a", "CAFE", None, None), ("b", "CAFE", None, None)]

    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.cwd = os.getcwd()
        os.chdir(self.dir.name)
        os.makedirs(os.path.dirname(r.ASSET))
        os.makedirs(r.DATA)
        make_db(r.ASSET, self.OLD, data_date="2026-12-01")
        for name in r.PRIMARY:  # 기본 데이터셋은 1MB 미만이면 잘못 받은 것으로 본다
            with open(os.path.join(r.DATA, name), "wb") as f:
                f.truncate(1_000_000)
        for name in ("restaurants.csv", ph.INFO_NAME):
            open(os.path.join(r.DATA, name), "w").close()
        self.built = self.OLD + [("c", "CAFE", None, None)]  # build_db.py 가 만들 결과
        self.fail = None        # 이 스크립트가 불리면 CalledProcessError
        self.calls = []
        self.asset_at_verify = None
        patches = [
            mock.patch.object(r, "run", self.fake_run),
            mock.patch.object(r.time, "strftime", lambda fmt: "2026-12-10"),
            mock.patch.object(r.geo, "has_geocoding_key", lambda: False),
            mock.patch.object(r.ph, "has_service_key", lambda: False),
            mock.patch.object(r.lo, "download", self.fake_download),
            mock.patch("builtins.print"),
        ]
        for p in patches:
            p.start()
            self.addCleanup(p.stop)

    def tearDown(self):
        os.chdir(self.cwd)
        self.dir.cleanup()

    def fake_run(self, *cmd):
        self.calls.append(cmd)
        if cmd[0] == self.fail:
            raise subprocess.CalledProcessError(1, cmd)
        if cmd[0] == "tools/build_db.py":
            opts = dict(a.split("=", 1) for a in cmd if a.startswith("--"))
            if os.path.exists(cmd[-1]):
                os.remove(cmd[-1])  # build_db.py 도 남아 있던 출력 파일을 지우고 새로 만든다
            make_db(cmd[-1], self.built, opts["--data-date"], opts["--data-revision"])
        if cmd[0] == "tools/verify_db.py":
            self.asset_at_verify = self.ids(r.ASSET)

    def fake_download(self, path, dataset):
        with open(path, "w", encoding="utf-8", newline="") as f:
            w = csv.writer(f)
            w.writerow(r.SOURCE_HEADERS)
            w.writerows([["x"] * len(r.SOURCE_HEADERS)] * self.source_rows)

    def main(self, *flags):
        with mock.patch.object(sys, "argv", ["refresh_data.py", *flags]):
            r.main()

    def ids(self, path):
        db = sqlite3.connect(path)
        try:
            return [row[0] for row in db.execute("SELECT id FROM places ORDER BY id")]
        finally:
            db.close()

    def scripts(self):
        return [c[0] for c in self.calls]

    def call(self, script):
        return next(c for c in self.calls if c[0] == script)

    # --- 인자 ---

    def test_unknown_flag_or_positional_argument_prints_usage(self):
        for flags in (("--nope",), ("somefile",)):
            with self.assertRaises(SystemExit) as e:
                self.main(*flags)
            self.assertIs(e.exception.code, r.__doc__)
        self.assertEqual(self.calls, [])

    def test_outside_repo_root_stops(self):
        os.remove(r.ASSET)
        with self.assertRaises(SystemExit) as e:
            self.main("--offline")
        self.assertIn("리포 루트", str(e.exception))

    # --- 빌드·비교·교체 ---

    def test_changed_data_is_verified_then_installed(self):
        self.main("--offline")
        self.assertEqual(self.ids(r.ASSET), ["a", "b", "c"])
        self.assertEqual(self.asset_at_verify, ["a", "b"])  # 검증은 교체 전에, 새 빌드 경로로
        self.assertEqual(self.call("tools/verify_db.py"), ("tools/verify_db.py", r.NEXT))
        self.assertEqual(self.scripts()[-2:], ["tools/verify_db.py", "-m"])  # 교체 뒤 tools 단위 테스트
        self.assertFalse(os.path.exists(r.NEXT) or os.path.exists(os.path.join(r.DATA, "petmap.prev.db")))
        self.assertNotIn("tools/publish_db.py", self.scripts())

    def test_build_gets_resolved_version_previous_asset_and_inputs_in_order(self):
        self.main("--offline")
        build = self.call("tools/build_db.py")
        self.assertIn("--data-date=2026-12-10", build)
        self.assertIn("--data-revision=1", build)
        self.assertIn(f"--previous={r.ASSET}", build)
        self.assertIn(f"--closed={os.path.join(r.DATA, 'closed.csv')}", build)
        self.assertEqual(list(build[-6:]), [os.path.join(r.DATA, n) for n in (
            *r.PRIMARY, "restaurants.csv", "hospitals.csv", "pharmacies.csv")] + [r.NEXT])
        self.assertEqual(r.meta_version(r.ASSET), ("2026-12-10", 1))

    def test_same_day_rebuild_bumps_revision_instead_of_date(self):
        make_db(r.ASSET + ".new", self.OLD, data_date="2026-12-10", data_revision=1)
        os.replace(r.ASSET + ".new", r.ASSET)
        self.main("--offline")
        self.assertEqual(r.meta_version(r.ASSET), ("2026-12-10", 2))

    def test_no_change_leaves_asset_and_removes_build(self):
        self.built = self.OLD
        before = os.path.getmtime(r.ASSET)
        self.main("--offline")
        self.assertEqual(r.meta_version(r.ASSET), ("2026-12-01", 0))  # 기준일도 그대로
        self.assertEqual(os.path.getmtime(r.ASSET), before)
        self.assertFalse(os.path.exists(r.NEXT))
        self.assertNotIn("tools/verify_db.py", self.scripts())

    def test_dry_run_keeps_asset_and_build(self):
        self.main("--offline", "--dry-run")
        self.assertEqual(self.ids(r.ASSET), ["a", "b"])
        self.assertEqual(self.ids(r.NEXT), ["a", "b", "c"])
        self.assertNotIn("tools/verify_db.py", self.scripts())

    def test_big_shrink_stops_unless_forced(self):
        many = [(f"p{i}", "CAFE", None, None) for i in range(200)]
        make_db(r.ASSET + ".new", many)
        os.replace(r.ASSET + ".new", r.ASSET)
        self.built = many[:150]
        with self.assertRaises(SystemExit) as e:
            self.main("--offline")
        self.assertIn("크게 줄었다", str(e.exception))
        self.assertEqual(len(self.ids(r.ASSET)), 200)
        self.assertTrue(os.path.exists(r.NEXT))  # 조사할 수 있게 남긴다
        self.main("--offline", "--force")
        self.assertEqual(len(self.ids(r.ASSET)), 150)

    def test_failed_verification_keeps_asset(self):
        self.fail = "tools/verify_db.py"
        with self.assertRaises(SystemExit) as e:
            self.main("--offline")
        self.assertIn("검증 실패", str(e.exception))
        self.assertEqual(self.ids(r.ASSET), ["a", "b"])
        self.assertTrue(os.path.exists(r.NEXT))

    def test_failed_tests_after_replacing_restore_asset(self):
        self.fail = "-m"
        with self.assertRaises(SystemExit):
            self.main("--offline")
        self.assertEqual(self.ids(r.ASSET), ["a", "b"])
        self.assertEqual(self.ids(r.NEXT), ["a", "b", "c"])

    # --- 오프라인 / 온라인 ---

    def test_offline_downloads_nothing_and_uses_cache_only(self):
        with mock.patch.object(r.lo, "download", side_effect=AssertionError("다운로드하면 안 된다")):
            self.main("--offline")
        hospital_runs = [c for c in self.calls if c[0] == "tools/fetch_hospitals.py"]
        self.assertEqual([c[1] for c in hospital_runs], [f"--dataset={d}" for d in r.lo.DATASETS])
        self.assertTrue(all("--cache-only" in c for c in hospital_runs))
        self.assertIn("--cache-only", self.call("tools/fetch_closures.py"))
        self.assertEqual(self.call("tools/fetch_pharmacy_hours.py"),
                         ("tools/fetch_pharmacy_hours.py", f"--csv={os.path.join(r.DATA, ph.INFO_NAME)}"))
        self.assertNotIn("tools/fetch_restaurants.py", self.scripts())

    def test_online_replaces_sources_and_fetches_with_keys(self):
        self.source_rows = 10
        with mock.patch.object(r.geo, "has_geocoding_key", lambda: True), \
                mock.patch.object(r.ph, "has_service_key", lambda: True):
            self.main()
        for d in r.lo.DATASETS:
            src = os.path.join(r.DATA, f"{d}_source.csv")
            self.assertTrue(os.path.exists(src))
            self.assertFalse(os.path.exists(src + ".tmp"))
        self.assertNotIn("--cache-only", self.call("tools/fetch_hospitals.py"))
        self.assertEqual(self.call("tools/fetch_pharmacy_hours.py"), ("tools/fetch_pharmacy_hours.py",))
        self.assertEqual(self.call("tools/fetch_restaurants.py"), ("tools/fetch_restaurants.py",))
        self.assertEqual(self.ids(r.ASSET), ["a", "b", "c"])

    def test_truncated_source_download_stops_before_converting(self):
        self.source_rows = 100
        self.fake_download(os.path.join(r.DATA, "animal_hospitals_source.csv"), "animal_hospitals")
        self.source_rows = 50
        with self.assertRaises(SystemExit) as e:
            self.main()
        self.assertIn("잘린", str(e.exception))
        self.assertEqual(self.calls, [])
        self.assertEqual(len(r.lo.read_source(os.path.join(r.DATA, "animal_hospitals_source.csv"))), 100)

    def test_force_passes_allow_transient_and_accepts_truncated_source(self):
        self.source_rows = 100
        self.fake_download(os.path.join(r.DATA, "animal_hospitals_source.csv"), "animal_hospitals")
        self.source_rows = 50
        with mock.patch.object(r.geo, "has_geocoding_key", lambda: True):
            self.main("--force")
        self.assertIn(r.geo.ALLOW_TRANSIENT, self.call("tools/fetch_hospitals.py"))
        self.assertIn(r.geo.ALLOW_TRANSIENT, self.call("tools/fetch_restaurants.py"))

    def test_no_pharmacy_hours_source_stops_unless_forced(self):
        os.remove(os.path.join(r.DATA, ph.INFO_NAME))
        with self.assertRaises(SystemExit) as e:
            self.main("--offline")
        self.assertIn("약국 운영시간", str(e.exception))
        self.assertNotIn("tools/build_db.py", self.scripts())
        self.calls.clear()
        self.main("--offline", "--force")
        self.assertNotIn("tools/fetch_pharmacy_hours.py", self.scripts())
        self.assertIn("tools/build_db.py", self.scripts())

    def test_missing_restaurants_csv_stops(self):
        os.remove(os.path.join(r.DATA, "restaurants.csv"))
        with self.assertRaises(SystemExit) as e:
            self.main("--offline")
        self.assertIn("restaurants.csv", str(e.exception))
        self.assertNotIn("tools/build_db.py", self.scripts())

    def test_missing_primary_dataset_offline_stops(self):
        os.remove(os.path.join(r.DATA, next(iter(r.PRIMARY))))
        with self.assertRaises(SystemExit) as e:
            self.main("--offline")
        self.assertIn("--offline", str(e.exception))
        self.assertEqual(self.calls, [])

    # --- 게시 ---

    def test_publish_runs_after_install_with_given_repo(self):
        self.main("--offline", "--publish=../site")
        self.assertEqual(self.calls[-1], ("tools/publish_db.py", "../site"))
        self.assertEqual(self.ids(r.ASSET), ["a", "b", "c"])

    def test_publish_defaults_to_sibling_checkout(self):
        self.main("--offline", "--publish")
        self.assertEqual(self.calls[-1], ("tools/publish_db.py", r.DEFAULT_PAGES_REPO))

    def test_publish_failure_keeps_new_asset_and_says_how_to_retry(self):
        self.fail = "tools/publish_db.py"
        with self.assertRaises(SystemExit) as e:
            self.main("--offline", "--publish=../site")
        self.assertIn("python3 tools/publish_db.py ../site", str(e.exception))
        self.assertEqual(self.ids(r.ASSET), ["a", "b", "c"])

    def test_published_manifest_ahead_of_today_sets_the_date(self):
        site = os.path.join(self.dir.name, "site")
        d = os.path.join(site, "petmap", "data", b.ROOM_IDENTITY_HASH)
        os.makedirs(d)
        with open(os.path.join(d, "manifest.json"), "w") as f:
            json.dump({"dataDate": "2026-12-10", "revision": 3}, f)
        self.main("--offline", f"--publish={site}")
        self.assertEqual(r.meta_version(r.ASSET), ("2026-12-10", 4))


if __name__ == "__main__":
    unittest.main()
