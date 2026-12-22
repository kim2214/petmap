#!/usr/bin/env python3
"""fetch_hospitals.py 테스트: python3 -m unittest tools/test_fetch_hospitals.py"""
import csv
import math
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(__file__))
import fetch_hospitals as f  # noqa: E402


def meters(lat1, lng1, lat2, lng2):
    return math.hypot((lat1 - lat2) * 111_000, (lng1 - lng2) * 111_000 * math.cos(math.radians(lat1)))


class TmConversionTest(unittest.TestCase):
    # 인허가 원본 좌표(EPSG:5174) ↔ 한국문화정보원 데이터셋의 같은 병원 위경도 (서로 독립된 출처)
    CASES = [
        ("광화문동물병원", 197383.197504794, 452972.118568389, 37.57904361, 126.971158),
        ("폴라동물병원", 201451.464239337, 453137.690825347, 37.58053865, 127.017216),
        ("라이프동물병원(제주)", 151223.623332152, -1403.5303111279, 33.48264785, 126.476003),
        ("희망종합동물병원(부산)", 385046.215020992, 179539.723961796, 35.09797296, 129.030146),
    ]

    def test_matches_independent_coordinates_within_5m(self):
        for name, x, y, lat, lng in self.CASES:
            got_lat, got_lng = f.tm5174_to_wgs84(x, y)
            self.assertLess(meters(got_lat, got_lng, lat, lng), 5.0, name)


class ToRowsTest(unittest.TestCase):
    def src(self, **kw):
        row = {"영업상태명": "영업/정상", "사업장명": "테스트동물병원", "좌표정보(X)": "197383.1975 ",
               "좌표정보(Y)": "452972.1186", "도로명주소": "서울특별시 종로구 자하문로 35-3",
               "지번주소": "서울특별시 종로구 통인동 1", "전화번호": "02-000-0000", "최종수정시점": "2025-01-02 03:04:05"}
        row.update(kw)
        return row

    def test_keeps_open_hospitals_as_pet_allowed_hospital_rows(self):
        rows, skipped_status, skipped_coord = f.to_rows([self.src()])
        self.assertEqual((len(rows), skipped_status, skipped_coord), (1, 0, 0))
        r = rows[0]
        self.assertEqual(r["카테고리3"], "동물병원")
        self.assertEqual(r["반려동물 동반 가능정보"], "Y")
        self.assertEqual(r["최종작성일"], "2025-01-02")
        self.assertAlmostEqual(float(r["위도"]), 37.579, places=2)

    def test_skips_closed_and_missing_coordinates(self):
        rows, skipped_status, skipped_coord = f.to_rows([
            self.src(영업상태명="폐업"),
            self.src(**{"좌표정보(X)": ""}),
            self.src(**{"좌표정보(X)": "-900000", "좌표정보(Y)": "0"}),  # 한국 범위 밖 좌표
        ])
        self.assertEqual((len(rows), skipped_status, skipped_coord), (0, 1, 2))

    def test_falls_back_to_lot_address(self):
        rows, _, _ = f.to_rows([self.src(도로명주소="")])
        self.assertEqual(rows[0]["도로명주소"], "서울특별시 종로구 통인동 1")


class GeocodeMissingTest(unittest.TestCase):
    """원본 좌표가 빈 영업 중 사업장을 주소 지오코딩으로 살리는 경로."""
    HIT = [37.5790, 126.9712, "서울특별시 종로구 자하문로 35-3", "서울특별시 종로구 통인동 1"]

    def src(self, **kw):
        row = {"관리번호": "A1", "영업상태명": "영업/정상", "사업장명": "테스트동물병원", "좌표정보(X)": "",
               "좌표정보(Y)": "", "도로명주소": "서울특별시 종로구 자하문로 35-3, 2층 (통인동)",
               "지번주소": "서울특별시 종로구 통인동 1 1통3반 통인빌딩 201호", "전화번호": "", "최종수정시점": ""}
        row.update(kw)
        return row

    def locate(self, rows, answers):
        cache, asked = {}, []

        def fill(queries):
            for q in queries:
                asked.append(q)
                cache[q] = answers.get(q)
        located, missing, self.undecided = f.locate_missing(rows, cache, fill)
        return located, missing, asked

    def test_unanswered_address_is_undecided_not_missing(self):
        """일시 오류로 답을 못 받은 주소(캐시에 없음)는 '좌표 없음'과 구분한다."""
        src = self.src()
        _, missing, undecided = f.locate_missing([src], {}, lambda qs: None)
        self.assertEqual((missing, undecided), (1, 1))

    def test_address_answered_with_no_result_is_decided(self):
        located, _, _ = self.locate([self.src()], {})
        self.assertEqual((located, self.undecided), ({}, 0))

    def test_row_located_by_lot_address_is_decided_even_if_road_query_failed(self):
        src = self.src()
        cache = {"서울특별시 종로구 통인동 1": self.HIT}
        located, _, undecided = f.locate_missing([src], cache, lambda qs: None)
        self.assertEqual((len(located), undecided), (1, 0))

    def test_same_district_name_in_another_city_is_rejected(self):
        src = self.src(도로명주소="부산광역시 중구 중앙대로 1", 지번주소="")
        daegu = [35.8690, 128.5940, "대구광역시 중구 중앙대로 1", "대구광역시 중구 동인동 1"]
        busan = [35.1000, 129.0320, "부산광역시 중구 중앙대로 1", "부산광역시 중구 중앙동 1"]
        self.assertFalse(f.plausible(daegu, src))
        self.assertTrue(f.plausible(busan, src))

    def test_renamed_province_still_matches(self):
        src = self.src(도로명주소="강원도 춘천시 중앙로 1", 지번주소="")
        self.assertTrue(f.plausible([37.88, 127.73, "강원특별자치도 춘천시 중앙로 1", ""], src))
        src = self.src(도로명주소="광주광역시 북구 무등로 1", 지번주소="")
        self.assertTrue(f.plausible([35.17, 126.91, "전남광주통합특별시 북구 무등로 1", ""], src))
        self.assertEqual(f.sido_key("전라북도"), f.sido_key("전북특별자치도"))
        self.assertNotEqual(f.sido_key("충청북도"), f.sido_key("충청남도"))

    def test_district_renamed_by_2026_split_still_matches(self):
        # 인허가 원본은 옛 구 이름, 지오코더는 새 구 이름 — 같은 곳이다
        src = self.src(도로명주소="인천광역시 중구 신포로 1", 지번주소="")
        self.assertTrue(f.plausible([37.47, 126.62, "인천광역시 제물포구 신포로 1", ""], src))
        self.assertTrue(f.plausible([37.49, 126.49, "인천광역시 영종구 신포로 1", ""], src))
        self.assertFalse(f.plausible([37.45, 126.70, "인천광역시 남동구 신포로 1", ""], src))
        # 반대 방향(원본이 새 이름, 결과가 옛 이름)도 같다
        src = self.src(도로명주소="인천광역시 서해구 서곶로 1", 지번주소="")
        self.assertTrue(f.plausible([37.54, 126.67, "인천광역시 서구 서곶로 1", ""], src))
        # 다른 시의 "중구" 가 새 이름으로 통과하지는 않는다
        src = self.src(도로명주소="부산광역시 중구 중앙대로 1", 지번주소="")
        self.assertFalse(f.plausible([35.10, 129.03, "부산광역시 제물포구 중앙대로 1", ""], src))

    def test_queries_drop_floor_and_building_detail(self):
        self.assertEqual(f.geocode_queries(self.src()),
                         ["서울특별시 종로구 자하문로 35-3", "서울특별시 종로구 통인동 1"])

    def test_geocoded_row_is_kept_with_source_address(self):
        src = self.src()
        located, missing, asked = self.locate([src], {"서울특별시 종로구 자하문로 35-3": self.HIT})
        self.assertEqual((missing, asked), (1, ["서울특별시 종로구 자하문로 35-3"]))
        rows, _, skipped_coord = f.to_rows([src], located=located)
        self.assertEqual((len(rows), skipped_coord), (1, 0))
        self.assertEqual(rows[0]["위도"], "37.5790000")
        self.assertEqual(rows[0]["도로명주소"], src["도로명주소"])

    def test_lot_address_is_asked_only_when_road_address_misses(self):
        located, _, asked = self.locate([self.src()], {"서울특별시 종로구 통인동 1": self.HIT})
        self.assertEqual(asked, ["서울특별시 종로구 자하문로 35-3", "서울특별시 종로구 통인동 1"])
        self.assertIn("A1", located)

    def test_result_in_another_district_is_rejected(self):
        wrong = [35.1, 129.0, "부산광역시 중구 자하문로 35", "부산광역시 중구 남포동 1"]
        located, _, _ = self.locate([self.src(지번주소="")], {"서울특별시 종로구 자하문로 35-3": wrong})
        self.assertEqual(located, {})

    def test_rows_with_coordinates_or_closed_are_not_asked(self):
        rows = [self.src(**{"좌표정보(X)": "197383.1975", "좌표정보(Y)": "452972.1186"}), self.src(영업상태명="폐업")]
        located, missing, asked = self.locate(rows, {})
        self.assertEqual((located, missing, asked), ({}, 0, []))


class PhoneFormatTest(unittest.TestCase):
    def test_adds_hyphens(self):
        self.assertEqual(f.format_phone("0222377582"), "02-2237-7582")
        self.assertEqual(f.format_phone("027236593"), "02-723-6593")
        self.assertEqual(f.format_phone("0317001234"), "031-700-1234")
        self.assertEqual(f.format_phone("03180167507"), "031-8016-7507")
        self.assertEqual(f.format_phone("01012345678"), "010-1234-5678")
        self.assertEqual(f.format_phone("050713795265"), "0507-1379-5265")
        self.assertEqual(f.format_phone("050-71379-5265"), "0507-1379-5265")
        self.assertEqual(f.format_phone("15881234"), "1588-1234")

    def test_already_formatted_is_unchanged(self):
        self.assertEqual(f.format_phone(" 02-2237-7582 "), "02-2237-7582")
        self.assertEqual(f.format_phone(""), "")

    def test_missing_area_code_uses_district(self):
        self.assertEqual(f.format_phone("22568275", "02"), "02-2256-8275")
        self.assertEqual(f.format_phone("80167507", "031"), "031-8016-7507")

    def test_unknown_shape_is_left_as_is(self):
        self.assertEqual(f.format_phone("22568275"), "22568275")   # 지역번호를 모름
        self.assertEqual(f.format_phone("03364142"), "03364142")   # 자릿수 부족
        self.assertEqual(f.format_phone("02087032720"), "02087032720")

    def test_format_phone_leaves_what_is_not_one_number(self):
        # 숫자만 뽑아 붙이면 다른 번호가 된다
        for raw in ("02-123-4567~8", "0311234567(내선 2)", "02-123-4567, 02-123-4568", "02-123-4567 / 010-1234-5678"):
            self.assertEqual(f.format_phone(raw), raw)
        self.assertEqual(f.format_phone("0130-123-4567"), "0130-123-4567")   # 적힌 앞자리가 지역번호가 아니다

    def test_format_phone_reads_common_separators(self):
        self.assertEqual(f.format_phone("(02)123-4567"), "02-123-4567")
        self.assertEqual(f.format_phone("02) 123-4567"), "02-123-4567")
        self.assertEqual(f.format_phone("031.700.1234"), "031-700-1234")
        self.assertEqual(f.format_phone("02 2237 7582"), "02-2237-7582")

    def test_district_area_codes_follow_the_data_not_the_province(self):
        def rows(addr, phone, n):
            return [{"도로명주소": addr, "전화번호": phone}] * n
        source = (rows("경기도 광명시 오리로 1", "0226121111", 6) + rows("경기도 성남시 분당구 판교로 1", "0317001111", 6)
                  + rows("경기도 성남시 분당구 판교로 2", "01012345678", 9)      # 휴대전화는 세지 않는다
                  + rows("강원특별자치도 속초시 중앙로 1", "0336311111", 2)     # 표본 부족
                  + rows("경기도 하남시 미사로 1", "0312221111", 3) + rows("경기도 하남시 미사로 2", "024801111", 3))  # 갈림
        self.assertEqual(f.district_area_codes(source), {"경기도 광명시": "02", "경기도 성남시": "031"})



class LandlineAreaTest(unittest.TestCase):
    def test_area_codes(self):
        self.assertEqual("02", f.landline_area("0222377582"))
        self.assertEqual("031", f.landline_area("0311234567"))
        # 영남권 지역번호는 05x 다 — 예전엔 안심번호(050x)와 함께 빠져 지역번호 보충이 이 지역에서만 안 됐다
        self.assertEqual("051", f.landline_area("0511234567"))
        self.assertEqual("055", f.landline_area("0551234567"))

    def test_numbers_without_area(self):
        for digits in ("01012345678", "050712345678", "07012345678", "0801234567", "15881234", "1234567"):
            self.assertIsNone(f.landline_area(digits), digits)

    def test_busan_district_gets_its_area_code(self):
        rows = [{"전화번호": f"051123456{i}", "도로명주소": "부산광역시 해운대구 센텀로 1"} for i in range(6)]
        self.assertEqual({"부산광역시 해운대구": "051"}, f.district_area_codes(rows))

class NoGeocodingKeyTest(unittest.TestCase):
    """지오코딩 키가 없는 체크아웃: 좌표 없는 곳을 통째로 빼지 않고 캐시로 채우며, 캐시에도 없으면 멈춘다."""
    ADDRESS = "서울특별시 종로구 자하문로 35-3"

    def run_main(self, cache, *flags):
        import contextlib
        import io
        import json
        import tempfile
        import unittest.mock
        import fetch_restaurants as geo
        with tempfile.TemporaryDirectory() as d:
            src = os.path.join(d, "source.csv")
            row = {"관리번호": "A1", "영업상태명": "영업/정상", "사업장명": "좌표없는동물병원", "좌표정보(X)": "",
                   "좌표정보(Y)": "", "도로명주소": self.ADDRESS, "지번주소": "", "전화번호": "", "최종수정시점": ""}
            with open(src, "w", encoding="utf-8", newline="") as fh:
                w = csv.DictWriter(fh, fieldnames=list(row))
                w.writeheader()
                w.writerow(row)
            cache_path = os.path.join(d, "geocode_cache.json")
            if cache is not None:
                with open(cache_path, "w", encoding="utf-8") as fh:
                    json.dump(cache, fh)
            out = os.path.join(d, "hospitals.csv")
            argv = ["fetch_hospitals.py", f"--csv={src}", f"--out={out}", f"--cache={cache_path}", *flags]
            with unittest.mock.patch.object(sys, "argv", argv), \
                    unittest.mock.patch.object(geo, "has_geocoding_key", return_value=False), \
                    contextlib.redirect_stdout(io.StringIO()):
                f.main()
            with open(out, encoding="utf-8") as fh:
                return [r["시설명"] for r in csv.DictReader(fh)]

    def test_cached_coordinates_are_used_without_a_key(self):
        cache = {self.ADDRESS: [37.5790, 126.9712, self.ADDRESS, ""]}
        self.assertEqual(self.run_main(cache), ["좌표없는동물병원"])

    def test_address_missing_from_cache_stops_instead_of_dropping_the_place(self):
        with self.assertRaises(SystemExit) as stop:
            self.run_main(None)
        self.assertIn("지오코딩 키", str(stop.exception))

    def test_allow_transient_drops_it_knowingly(self):
        self.assertEqual(self.run_main(None, "--allow-transient"), [])

    def test_address_known_to_have_no_result_is_not_a_stop(self):
        self.assertEqual(self.run_main({self.ADDRESS: None}), [])


class CacheOnlyTest(NoGeocodingKeyTest):
    """--cache-only(refresh_data.py --offline): 캐시에 없는 주소가 남으면 키가 없을 때처럼 멈춘다."""

    def run_main(self, cache, *flags):
        return super().run_main(cache, "--cache-only", *flags)

    def test_address_missing_from_cache_stops_instead_of_dropping_the_place(self):
        with self.assertRaises(SystemExit) as stop:
            self.run_main(None)
        self.assertIn("--cache-only", str(stop.exception))


class DownloadCheckedTest(unittest.TestCase):
    """단독 실행의 내려받기: 잘린 파일이 직전 원본을 덮지 않는다."""

    def setUp(self):
        import tempfile
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.path = os.path.join(self.tmp.name, "animal_hospitals_source.csv")

    def write(self, path, rows, headers=f.SOURCE_HEADERS):
        with open(path, "w", encoding="cp949", newline="") as fh:
            w = csv.writer(fh)
            w.writerow(headers)
            w.writerows([[f"v{i}"] * len(headers) for i in range(rows)])

    def download(self, rows, headers=f.SOURCE_HEADERS, **kw):
        import unittest.mock
        with unittest.mock.patch.object(f, "download", lambda path, dataset: self.write(path, rows, headers)):
            f.download_checked(self.path, "animal_hospitals", **kw)

    def rows(self):
        return len(f.read_source(self.path))

    def test_first_download_is_installed(self):
        self.download(1000)
        self.assertEqual(self.rows(), 1000)
        self.assertFalse(os.path.exists(self.path + ".tmp"))

    def test_truncated_download_keeps_the_previous_source(self):
        self.write(self.path, 1000)
        with self.assertRaises(SystemExit) as stop:
            self.download(600)
        self.assertIn("잘린", str(stop.exception))
        self.assertIn(f.ALLOW_SHRINK, str(stop.exception))
        self.assertEqual(self.rows(), 1000)

    def test_allow_shrink_installs_it_knowingly(self):
        self.write(self.path, 1000)
        self.download(600, allow_shrink=True)
        self.assertEqual(self.rows(), 600)

    def test_changed_format_cannot_be_forced(self):
        self.write(self.path, 1000)
        headers = [h if h != "전화번호" else "소재지전화" for h in f.SOURCE_HEADERS]
        with self.assertRaises(SystemExit):
            self.download(1000, headers, allow_shrink=True)
        self.assertEqual(self.rows(), 1000)
        self.assertIn("전화번호", f.read_source(self.path)[0])


if __name__ == "__main__":
    unittest.main()
