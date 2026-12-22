#!/usr/bin/env python3
"""fetch_closures.py / build_db 폐업 제외 테스트: python3 -m unittest tools/test_fetch_closures.py"""
import csv
import os
import sys
import tempfile
import unittest
import unittest.mock

sys.path.insert(0, os.path.dirname(__file__))
import build_db as b  # noqa: E402
import fetch_closures as fc  # noqa: E402

# 광화문동물병원 좌표(EPSG:5174) — test_fetch_hospitals 와 같은 기준점
X, Y = 197383.197504794, 452972.118568389


def src(name, status, x=X, y=Y, closed_date=""):
    return {"사업장명": name, "영업상태명": status, "좌표정보(X)": str(x), "좌표정보(Y)": str(y), "폐업일자": closed_date}


class ClosedRowsTest(unittest.TestCase):
    def test_closed_without_open_record_nearby(self):
        rows = fc.closed_rows([src("행복동물병원", "폐업", closed_date="2024-01-02")], "HOSPITAL")
        self.assertEqual(len(rows), 1)
        self.assertEqual((rows[0]["category"], rows[0]["closedDate"]), ("HOSPITAL", "2024-01-02"))

    def test_reopened_at_same_place_is_not_closed(self):
        rows = fc.closed_rows([src("행복 동물병원", "폐업"), src("행복동물병원", "영업/정상", x=X + 30)], "HOSPITAL")
        self.assertEqual(rows, [])

    def test_open_record_far_away_does_not_cancel(self):
        # 같은 이름의 다른 지점(수 km)은 이 폐업 기록과 무관
        rows = fc.closed_rows([src("행복동물병원", "폐업"), src("행복동물병원", "영업/정상", x=X + 5000)], "HOSPITAL")
        self.assertEqual(len(rows), 1)

    def test_reopened_without_source_coordinates_uses_geocoded_position(self):
        # 재허가 기록의 좌표가 비어 있어도 주소 지오코딩 위치가 같은 자리면 폐업으로 보지 않는다
        lat, lng = fc.lo.tm5174_to_wgs84(X, Y)
        reopened = dict(src("행복동물병원", "영업/정상", x="", y=""), 관리번호="N1")
        rows_ = [src("행복동물병원", "폐업"), reopened]
        self.assertEqual(len(fc.closed_rows(rows_, "HOSPITAL")), 1)
        self.assertEqual(fc.closed_rows(rows_, "HOSPITAL", located={"N1": (lat, lng)}), [])

    def test_suspended_is_not_closed(self):
        self.assertEqual(fc.closed_rows([src("행복동물병원", "휴업")], "HOSPITAL"), [])
        self.assertEqual(len(fc.closed_rows([src("행복동물병원", "취소/말소/만료/정지/중지")], "HOSPITAL")), 1)


class LooseFlagTest(unittest.TestCase):
    """둘레 150m 에 영업 중인 인허가가 하나도 없는 폐업 기록만 loose — 이름이 정확히 안 맞아도 폐업으로 본다."""

    def test_no_live_licence_around_is_loose(self):
        rows = fc.closed_rows([src("미래약국", "폐업")], "PHARMACY")
        self.assertEqual([r["loose"] for r in rows], ["1"])

    def test_any_live_licence_nearby_makes_it_strict(self):
        # 같은 건물에 다른 이름으로 영업 중인 곳이 있다 — 이름을 바꿔 다시 허가받았거나 다른 사업자일 수 있다
        for status in ("영업/정상", "휴업"):
            rows = fc.closed_rows([src("미래약국", "폐업"), src("셀메드미래약국", status, x=X + 80)], "PHARMACY")
            self.assertEqual([(r["name"], r["loose"]) for r in rows], [("미래약국", "")], status)

    def test_live_licence_farther_than_150m_does_not_count(self):
        rows = fc.closed_rows([src("미래약국", "폐업"), src("다른약국", "영업/정상", x=X + 400)], "PHARMACY")
        self.assertEqual([r["loose"] for r in rows], ["1"])

    def test_other_closed_records_do_not_count_as_live(self):
        rows = fc.closed_rows([src("미래약국", "폐업"), src("옛날약국", "취소/말소/만료/정지/중지", x=X + 20)], "PHARMACY")
        self.assertEqual(sorted(r["loose"] for r in rows), ["1", "1"])


class BuildDbClosedTest(unittest.TestCase):
    def test_is_closed_matches_category_name_and_distance(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "closed.csv")
            with open(path, "w", encoding="utf-8", newline="") as f:
                w = csv.DictWriter(f, fieldnames=fc.OUT_COLUMNS)
                w.writeheader()
                w.writerow({"category": "PHARMACY", "name": "(주)온누리 약국", "lat": "37.5", "lng": "127.0",
                            "status": "폐업", "closedDate": "2025-01-01"})
            closed = b.read_closed(path)
        self.assertTrue(b.is_closed(closed, "PHARMACY", "온누리약국", 37.5005, 127.0))   # 약 55m
        self.assertFalse(b.is_closed(closed, "PHARMACY", "온누리약국", 37.502, 127.0))   # 약 220m
        self.assertFalse(b.is_closed(closed, "HOSPITAL", "온누리약국", 37.5, 127.0))     # 다른 업종
        self.assertFalse(b.is_closed(closed, "PHARMACY", "새온누리약국", 37.5, 127.0))   # 다른 이름

    def closed_list(self, *rows):
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "closed.csv")
            with open(path, "w", encoding="utf-8", newline="") as f:
                w = csv.DictWriter(f, fieldnames=fc.OUT_COLUMNS)
                w.writeheader()
                for category, name, loose in rows:
                    w.writerow({"category": category, "name": name, "lat": "37.5", "lng": "127.0",
                                "status": "폐업", "closedDate": "2026-01-14", "loose": loose})
            return b.read_closed(path)

    def test_loose_closure_matches_spelling_variants_nearby(self):
        closed = self.closed_list(("PHARMACY", "미래약국", "1"), ("HOSPITAL", "인성동물병원(출장전문)", "1"),
                                  ("HOSPITAL", "김태오 동물병원", "1"))
        self.assertTrue(b.is_closed(closed, "PHARMACY", "셀메드미래약국", 37.5002, 127.0))        # 체인 접두어
        self.assertTrue(b.is_closed(closed, "HOSPITAL", "인성동물병원 출장전문", 37.5002, 127.0))  # 괄호 표기
        self.assertTrue(b.is_closed(closed, "HOSPITAL", "김태오가축병원", 37.5002, 127.0))
        self.assertFalse(b.is_closed(closed, "PHARMACY", "셀메드미래약국", 37.501, 127.0))        # 약 110m — 다른 자리
        self.assertFalse(b.is_closed(closed, "PHARMACY", "행복약국", 37.5, 127.0))                # 다른 이름
        self.assertFalse(b.is_closed(closed, "HOSPITAL", "셀메드미래약국", 37.5, 127.0))          # 다른 업종

    def test_strict_closure_needs_the_exact_name(self):
        closed = self.closed_list(("PHARMACY", "미래약국", ""))
        self.assertFalse(b.is_closed(closed, "PHARMACY", "셀메드미래약국", 37.5, 127.0))
        self.assertTrue(b.is_closed(closed, "PHARMACY", "미래 약국", 37.5, 127.0))

    def test_closed_list_without_loose_column_still_reads(self):
        # 이전 버전의 closed.csv (열 없음) → 정확한 이름만 본다
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "closed.csv")
            with open(path, "w", encoding="utf-8", newline="") as f:
                f.write("category,name,lat,lng,status,closedDate\nPHARMACY,미래약국,37.5,127.0,폐업,2026-01-14\n")
            closed = b.read_closed(path)
        self.assertTrue(b.is_closed(closed, "PHARMACY", "미래약국", 37.5, 127.0))
        self.assertFalse(b.is_closed(closed, "PHARMACY", "셀메드미래약국", 37.5, 127.0))



class MainTest(unittest.TestCase):
    """스크립트 전체 경로 — 다른 스크립트의 함수(locate_missing) 반환값이 바뀌면 여기서 걸린다."""

    def test_cache_only_run_writes_closed_list(self):
        with tempfile.TemporaryDirectory() as d:
            paths = {}
            for kind in ("hospitals", "pharmacies"):
                paths[kind] = os.path.join(d, kind + "_source.csv")
                rows = [src("행복동물병원", "폐업", closed_date="2024-01-02"),
                        {**src("좌표없는동물병원", "영업/정상", x="", y=""), "관리번호": "A1",
                         "도로명주소": "서울특별시 종로구 자하문로 35-3", "지번주소": ""}]
                with open(paths[kind], "w", encoding="utf-8", newline="") as f:
                    w = csv.DictWriter(f, fieldnames=list(rows[1]))
                    w.writeheader()
                    w.writerows(rows)
            out = os.path.join(d, "closed.csv")
            argv = ["fetch_closures.py", f"--out={out}", "--cache-only",
                    f"--hospitals={paths['hospitals']}", f"--pharmacies={paths['pharmacies']}"]
            with unittest.mock.patch.object(sys, "argv", argv), unittest.mock.patch("builtins.print"):
                fc.main()
            with open(out, encoding="utf-8") as f:
                self.assertEqual([r["name"] for r in csv.DictReader(f)], ["행복동물병원"] * 2)

    def test_without_a_key_the_cache_still_marks_relicensed_places_as_open(self):
        # 같은 이름이 폐업 + (좌표 없이) 영업 중으로 함께 있다. 키가 없다고 캐시를 안 쓰면 폐업으로 잡힌다.
        import json
        with tempfile.TemporaryDirectory() as d:
            paths = {}
            for kind in ("hospitals", "pharmacies"):
                paths[kind] = os.path.join(d, kind + "_source.csv")
                rows = [{**src("행복동물병원", "폐업", closed_date="2024-01-02"), "관리번호": "A0",
                         "도로명주소": "", "지번주소": ""},
                        {**src("행복동물병원", "영업/정상", x="", y=""), "관리번호": "A1",
                         "도로명주소": "서울특별시 종로구 자하문로 35-3", "지번주소": ""}]
                with open(paths[kind], "w", encoding="utf-8", newline="") as f:
                    w = csv.DictWriter(f, fieldnames=list(rows[1]))
                    w.writeheader()
                    w.writerows(rows)
            lat, lng = fc.lo.tm5174_to_wgs84(X, Y)
            with open(os.path.join(d, "geocode_cache.json"), "w", encoding="utf-8") as f:
                json.dump({"서울특별시 종로구 자하문로 35-3": [lat, lng, "서울특별시 종로구 자하문로 35-3", ""]}, f)
            out = os.path.join(d, "closed.csv")
            argv = ["fetch_closures.py", f"--out={out}",
                    f"--hospitals={paths['hospitals']}", f"--pharmacies={paths['pharmacies']}"]
            with unittest.mock.patch.object(sys, "argv", argv), unittest.mock.patch("builtins.print"), \
                    unittest.mock.patch.object(fc.geo, "has_geocoding_key", return_value=False):
                fc.main()
            with open(out, encoding="utf-8") as f:
                self.assertEqual(list(csv.DictReader(f)), [])


if __name__ == "__main__":
    unittest.main()
