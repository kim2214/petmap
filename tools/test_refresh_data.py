#!/usr/bin/env python3
"""refresh_data.py 테스트: python3 -m unittest tools/test_refresh_data.py"""
import csv
import json
import os
import sqlite3
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(__file__))
import build_db as b  # noqa: E402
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


if __name__ == "__main__":
    unittest.main()
