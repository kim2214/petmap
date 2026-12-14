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


def make_db(path, places, data_date="2026-12-01"):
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
    db.commit()
    db.close()


def pharmacies(n, filled, prefix="p"):
    """약국 n곳 — 앞의 filled 곳만 전화·운영시간이 있다"""
    return [(f"{prefix}{i}", "PHARMACY", "02-000-0000" if i < filled else None,
             "매일 09:00~18:00" if i < filled else None) for i in range(n)]


class ResolveDataDateTest(unittest.TestCase):
    def test_today_when_later_than_everything(self):
        self.assertEqual(("2026-12-20", None), r.resolve_data_date(None, "2026-12-20", "2026-12-15", "2026-12-15"))

    def test_default_moves_past_published_date(self):
        # 게시본이 오늘보다 앞서 있으면(같은 날 여러 번 고쳐 날짜를 밀어 둔 상태) 그 다음 날
        date, note = r.resolve_data_date(None, "2026-12-14", "2026-12-15", "2026-12-15")
        self.assertEqual("2026-12-16", date)
        self.assertIn("2026-12-16", note)

    def test_default_same_day_as_published_moves_one_day(self):
        self.assertEqual("2026-12-15", r.resolve_data_date(None, "2026-12-14", "2026-12-10", "2026-12-14")[0])

    def test_default_month_rollover(self):
        self.assertEqual("2027-01-01", r.resolve_data_date(None, "2026-12-31", "2026-12-31", "2026-12-31")[0])

    def test_unpublished_asset_date_can_be_reused(self):
        # 아직 게시하지 않은 에셋을 같은 날 다시 빌드하는 건 괜찮다
        self.assertEqual(("2026-12-14", None), r.resolve_data_date(None, "2026-12-14", "2026-12-14", "2026-12-10"))

    def test_default_never_earlier_than_asset(self):
        self.assertEqual("2026-12-15", r.resolve_data_date(None, "2026-12-14", "2026-12-15", None)[0])

    def test_no_published_manifest(self):
        self.assertEqual(("2026-12-14", None), r.resolve_data_date(None, "2026-12-14", "2026-12-01", None))

    def test_explicit_date_not_after_published_stops_before_building(self):
        with self.assertRaises(SystemExit) as e:
            r.resolve_data_date("2026-12-15", "2026-12-14", "2026-12-15", "2026-12-15")
        self.assertIn("2026-12-16", str(e.exception))

    def test_explicit_date_earlier_than_asset_stops(self):
        with self.assertRaises(SystemExit):
            r.resolve_data_date("2026-12-10", "2026-12-14", "2026-12-12", None)

    def test_explicit_valid_date_is_kept(self):
        self.assertEqual(("2026-12-18", None), r.resolve_data_date("2026-12-18", "2026-12-14", "2026-12-15", "2026-12-15"))

    def test_malformed_date(self):
        with self.assertRaises(SystemExit):
            r.resolve_data_date("12/18", "2026-12-14", None, None)


class PublishedDataDateTest(unittest.TestCase):
    def test_reads_manifest_of_current_schema(self):
        with tempfile.TemporaryDirectory() as repo:
            self.assertIsNone(r.published_data_date(repo))
            out = os.path.join(repo, "petmap", "data", b.ROOM_IDENTITY_HASH)
            os.makedirs(out)
            with open(os.path.join(out, "manifest.json"), "w", encoding="utf-8") as f:
                json.dump({"dataDate": "2026-12-15"}, f)
            self.assertEqual("2026-12-15", r.published_data_date(repo))

    def test_missing_checkout(self):
        self.assertIsNone(r.published_data_date("/nonexistent/kim2214.github.io"))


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
        self.assertEqual("2026-12-01", r.meta_data_date(self.old))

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


if __name__ == "__main__":
    unittest.main()
