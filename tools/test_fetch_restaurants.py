#!/usr/bin/env python3
"""fetch_restaurants.py 테스트: python3 -m unittest tools/test_fetch_restaurants.py"""
import datetime
import json
import os
import sys
import tempfile
import unittest
import zipfile
import urllib.error
from unittest import mock

sys.path.insert(0, os.path.dirname(__file__))
import fetch_restaurants as fr  # noqa: E402

HIT = (37.5, 127.0, "서울특별시 중구 세종대로 110", "서울특별시 중구 태평로1가 31")


def http_error(code):
    return urllib.error.HTTPError("https://example", code, "err", {}, None)


def geocoder(*providers):
    g = fr.Geocoder({"naver.map.clientId": "id", "naver.map.clientSecret": "secret"})
    g.providers = [(f"p{i}", fn) for i, fn in enumerate(providers)]
    return g


@mock.patch.object(fr.time, "sleep", lambda _: None)
class GeocodeTest(unittest.TestCase):
    def test_hit(self):
        self.assertEqual(geocoder(lambda a: HIT).geocode("주소"), HIT)

    def test_no_result_is_none_so_it_is_cached(self):
        self.assertIsNone(geocoder(lambda a: None).geocode("주소"))

    def test_server_error_twice_is_transient(self):
        def fail(a):
            raise http_error(503)
        self.assertIs(geocoder(fail).geocode("주소"), fr.TRANSIENT)

    def test_network_error_twice_is_transient(self):
        def fail(a):
            raise urllib.error.URLError("timeout")
        self.assertIs(geocoder(fail).geocode("주소"), fr.TRANSIENT)

    def test_retry_once_then_hit(self):
        calls = []

        def flaky(a):
            calls.append(a)
            if len(calls) == 1:
                raise http_error(429)
            return HIT
        self.assertEqual(geocoder(flaky).geocode("주소"), HIT)

    def test_fallback_provider_hit_wins_over_transient(self):
        def fail(a):
            raise http_error(500)
        self.assertEqual(geocoder(fail, lambda a: HIT).geocode("주소"), HIT)

    def test_auth_error_stops(self):
        def denied(a):
            raise http_error(401)
        with self.assertRaises(SystemExit):
            geocoder(denied).geocode("주소")


class SaveCacheTest(unittest.TestCase):
    def test_atomic_write_leaves_no_tmp(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "cache.json")
            fr.save_cache({"주소": list(HIT), "없음": None}, path)
            with open(path, encoding="utf-8") as f:
                self.assertEqual(json.load(f), {"주소": list(HIT), "없음": None})
            self.assertEqual(os.listdir(d), ["cache.json"])


class FakeGeocoder:
    providers = [("fake", None)]

    def __init__(self, answers):
        self.answers, self.asked = answers, []

    def geocode(self, q):
        self.asked.append(q)
        a = self.answers[q]
        return a.pop(0) if isinstance(a, list) else a  # 목록이면 물을 때마다 다음 답


DAY = datetime.date(2026, 12, 1)


@mock.patch.object(fr.time, "sleep", lambda _: None)
@mock.patch.object(fr, "save_cache", lambda cache, path: None)
@mock.patch("builtins.print", lambda *a, **k: None)
class FillCacheTest(unittest.TestCase):
    def test_transient_address_is_asked_again_and_recovers(self):
        g = FakeGeocoder({"a": HIT, "b": [fr.TRANSIENT, HIT]})
        cache = {}
        self.assertEqual(fr.fill_cache(["a", "b"], cache, "x", g), [])
        self.assertEqual(g.asked, ["a", "b", "b"])
        self.assertEqual(cache, {"a": list(HIT), "b": list(HIT), fr.MISS_DATES_KEY: {}})

    def test_still_transient_is_returned_and_not_cached(self):
        g = FakeGeocoder({"a": None, "b": [fr.TRANSIENT, fr.TRANSIENT, fr.TRANSIENT]})
        cache = {}
        self.assertEqual(fr.fill_cache(["a", "b"], cache, "x", g, today=DAY), ["b"])
        self.assertEqual(cache, {"a": None, fr.MISS_DATES_KEY: {"a": "2026-12-01"}})

    def test_cached_addresses_are_not_asked(self):
        g = FakeGeocoder({})
        self.assertEqual(fr.fill_cache(["a"], {"a": None}, "x", g), [])
        self.assertEqual(g.asked, [])

    # --- "결과 없음"은 영구 캐시가 아니다 ---

    def test_recent_miss_is_not_asked_again(self):
        g = FakeGeocoder({})
        cache = {"a": None, fr.MISS_DATES_KEY: {"a": "2026-11-20"}}
        self.assertEqual(fr.fill_cache(["a"], cache, "x", g, today=DAY), [])
        self.assertEqual(g.asked, [])

    def test_old_miss_is_asked_again_and_can_become_a_hit(self):
        g = FakeGeocoder({"a": HIT})
        cache = {"a": None, fr.MISS_DATES_KEY: {"a": "2026-11-01"}}
        self.assertEqual(fr.fill_cache(["a"], cache, "x", g, today=DAY), [])
        self.assertEqual(g.asked, ["a"])
        self.assertEqual(cache, {"a": list(HIT), fr.MISS_DATES_KEY: {}})

    def test_old_miss_still_missing_restarts_the_clock(self):
        g = FakeGeocoder({"a": None})
        cache = {"a": None, fr.MISS_DATES_KEY: {"a": "2026-11-01"}}
        fr.fill_cache(["a"], cache, "x", g, today=DAY)
        self.assertEqual(cache, {"a": None, fr.MISS_DATES_KEY: {"a": "2026-12-01"}})

    def test_transient_while_rechecking_keeps_the_miss_and_is_not_undecided(self):
        g = FakeGeocoder({"a": fr.TRANSIENT})
        cache = {"a": None, fr.MISS_DATES_KEY: {"a": "2026-11-01"}}
        self.assertEqual(fr.fill_cache(["a"], cache, "x", g, today=DAY), [])
        self.assertEqual(g.asked, ["a"])  # 재확인은 쉬었다 다시 묻지 않는다
        self.assertEqual(cache, {"a": None, fr.MISS_DATES_KEY: {"a": "2026-11-01"}})

    def test_undated_miss_from_old_cache_starts_counting_today_and_is_saved(self):
        g, saved = FakeGeocoder({}), []
        cache = {"a": None}
        with mock.patch.object(fr, "save_cache", lambda c, path: saved.append(path)):
            fr.fill_cache(["a"], cache, "x", g, today=DAY)
        self.assertEqual(g.asked, [])
        self.assertEqual(cache[fr.MISS_DATES_KEY], {"a": "2026-12-01"})
        self.assertEqual(saved, ["x"])

    def test_recheck_alone_is_skipped_without_a_key(self):
        cache = {"a": None, fr.MISS_DATES_KEY: {"a": "2026-11-01"}}
        with mock.patch.object(fr, "has_geocoding_key", lambda: False):
            self.assertEqual(fr.fill_cache(["a"], cache, "x", today=DAY), [])  # Geocoder 를 만들지 않는다(키 없음 오류 없음)
        self.assertIsNone(cache["a"])

    def test_hits_are_never_asked_again(self):
        g = FakeGeocoder({})
        fr.fill_cache(["a"], {"a": list(HIT), fr.MISS_DATES_KEY: {"a": "2020-01-01"}}, "x", g, today=DAY)
        self.assertEqual(g.asked, [])


def write_xlsx(path, rows, shared=None):
    """rows: [[(참조 | None, 값, 공유문자열 여부)]] 로 최소한의 xlsx 를 만든다."""
    def cell(ref, value, is_shared):
        r = f' r="{ref}"' if ref else ""
        if value is None:
            return f"<c{r}/>"
        if is_shared:
            return f'<c{r} t="s"><v>{value}</v></c>'
        return f'<c{r} t="inlineStr"><is><t>{value}</t></is></c>'
    sheet = "<worksheet><sheetData>" + "".join(
        f'<row r="{n}">' + "".join(cell(*c) for c in row) + "</row>" for n, row in enumerate(rows, 1)
    ) + "</sheetData></worksheet>"
    with zipfile.ZipFile(path, "w") as z:
        z.writestr("xl/worksheets/sheet1.xml", sheet)
        if shared is not None:
            z.writestr("xl/sharedStrings.xml", "<sst>" + "".join(f"<si><t>{t}</t></si>" for t in shared) + "</sst>")


class ReadExcelRowsTest(unittest.TestCase):
    HEADER = [("A1", "연번", False), ("B1", "업소명", False), ("C1", "업종", False),
              ("D1", "지역", False), ("E1", "업소주소", False), ("F1", "비고", False)]

    def read(self, rows, shared=None):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "a.xlsx")
            write_xlsx(path, [self.HEADER] + rows, shared)
            return fr.read_excel_rows(path)

    def test_full_row(self):
        rows = self.read([[("A2", "1", False), ("B2", "멍카페", False), ("C2", "휴게음식점", False),
                           ("D2", "서울", False), ("E2", "서울특별시 중구 세종대로 1", False), ("F2", "", False)]])
        self.assertEqual(rows, [{"name": "멍카페", "type": "휴게음식점", "region": "서울",
                                 "addr": "서울특별시 중구 세종대로 1"}])

    def test_omitted_empty_cell_does_not_shift_later_columns(self):
        # 지역(D)이 비어 셀 자체가 없다 — 순서대로만 담으면 주소가 지역 자리로 밀리고 행이 버려졌다
        rows = self.read([[("A2", "1", False), ("B2", "멍카페", False), ("C2", "휴게음식점", False),
                           ("E2", "서울특별시 중구 세종대로 1", False), ("F2", "메모", False)]])
        self.assertEqual(rows, [{"name": "멍카페", "type": "휴게음식점", "region": "",
                                 "addr": "서울특별시 중구 세종대로 1"}])

    def test_row_missing_trailing_cells_is_kept(self):
        rows = self.read([[("A2", "1", False), ("B2", "멍카페", False), ("C2", "휴게음식점", False),
                           ("D2", "서울", False), ("E2", "서울특별시 중구 세종대로 1", False)]])
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["addr"], "서울특별시 중구 세종대로 1")

    def test_self_closing_and_shared_string_cells(self):
        rows = self.read([[("A2", "1", False), ("B2", 0, True), ("C2", 1, True), ("D2", None, False),
                           ("E2", 2, True)]], shared=["멍&amp;냥", "일반음식점", "부산광역시 해운대구 1"])
        self.assertEqual(rows, [{"name": "멍&냥", "type": "일반음식점", "region": "", "addr": "부산광역시 해운대구 1"}])

    def test_cells_without_references_fall_back_to_order(self):
        rows = self.read([[(None, "1", False), (None, "멍카페", False), (None, "휴게음식점", False),
                           (None, "서울", False), (None, "서울특별시 중구 1", False)]])
        self.assertEqual(rows[0]["addr"], "서울특별시 중구 1")

    def test_blank_rows_are_skipped(self):
        self.assertEqual(self.read([[("A2", "", False)], []]), [])

    def test_missing_required_header_stops(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "a.xlsx")
            write_xlsx(path, [[("A1", "연번", False), ("B1", "업소명", False)]])
            with self.assertRaises(SystemExit):
                fr.read_excel_rows(path)

    def test_column_index(self):
        self.assertEqual([fr.column_index(r) for r in ("A1", "E12", "Z3", "AA1", "AB7", "", None, "5")],
                         [0, 4, 25, 26, 27, None, None, None])


class DownloadExcelCheckedTest(unittest.TestCase):
    """내려받은 엑셀이 읽히지 않으면 직전 원본을 그대로 둔다."""
    ROW = [("A2", "1", False), ("B2", "멍카페", False), ("C2", "휴게음식점", False),
           ("D2", "서울", False), ("E2", "서울특별시 중구 세종대로 1", False)]

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.path = os.path.join(self.tmp.name, "restaurants_source.xlsx")
        write_xlsx(self.path, [ReadExcelRowsTest.HEADER, self.ROW])

    def test_good_download_replaces_the_source(self):
        second = [(ref.replace("2", "3"), v, sh) for ref, v, sh in self.ROW]
        with mock.patch.object(fr, "download_excel",
                               lambda path: write_xlsx(path, [ReadExcelRowsTest.HEADER, self.ROW, second])):
            fr.download_excel_checked(self.path)
        self.assertEqual(len(fr.read_excel_rows(self.path)), 2)
        self.assertFalse(os.path.exists(self.path + ".tmp"))

    def test_truncated_download_keeps_the_previous_source(self):
        def truncated(path):
            with open(path, "wb") as fh:
                fh.write(b"PK\x03\x04 cut off")
        with mock.patch.object(fr, "download_excel", truncated), self.assertRaises(SystemExit):
            fr.download_excel_checked(self.path)
        self.assertEqual(len(fr.read_excel_rows(self.path)), 1)

    def test_empty_list_keeps_the_previous_source(self):
        with mock.patch.object(fr, "download_excel", lambda path: write_xlsx(path, [ReadExcelRowsTest.HEADER])), \
                self.assertRaises(SystemExit):
            fr.download_excel_checked(self.path)
        self.assertEqual(len(fr.read_excel_rows(self.path)), 1)


class TransientStopTest(unittest.TestCase):
    def test_nothing_undecided_continues(self):
        self.assertIsNone(fr.transient_stop(0, "음식점", allow=False))

    def test_undecided_stops(self):
        self.assertIn("중단", fr.transient_stop(3, "음식점", allow=False))

    def test_allow_continues(self):
        with mock.patch("builtins.print"):
            self.assertIsNone(fr.transient_stop(3, "음식점", allow=True))


if __name__ == "__main__":
    unittest.main()
