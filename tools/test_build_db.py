#!/usr/bin/env python3
"""build_db.py 의 순수 함수 테스트: python3 -m unittest tools/test_build_db.py"""
import contextlib
import csv
import io
import json
import os
import sqlite3
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(__file__))
import build_db as b  # noqa: E402


class ParseMaxPetKgTest(unittest.TestCase):
    def test_all_and_variants(self):
        self.assertEqual(b.parse_max_pet_kg("모두 가능"), 999.0)
        self.assertEqual(b.parse_max_pet_kg("모두 가능, 고양이, 포유류 특수동물"), 999.0)
        self.assertEqual(b.parse_max_pet_kg("12kg 이하, 금요일은 모두 가능"), 999.0)

    def test_kg_bounds(self):
        self.assertEqual(b.parse_max_pet_kg("10kg 이하"), 10.0)
        self.assertEqual(b.parse_max_pet_kg("10kg 미만"), 9.99)
        self.assertEqual(b.parse_max_pet_kg("5KG 미만"), 4.99)
        self.assertEqual(b.parse_max_pet_kg("10kg 이내"), 10.0)
        self.assertEqual(b.parse_max_pet_kg("5kg 미만 소형"), 4.99)
        self.assertEqual(b.parse_max_pet_kg("10kg, 체고 40cm 이하"), 10.0)
        # 주말/평일 등 숫자가 여럿이면 보수적으로 최소값
        self.assertEqual(b.parse_max_pet_kg("주말 8kg, 평일 12kg 이하"), 8.0)
        self.assertEqual(b.parse_max_pet_kg("20Kg 이하 소형,중형"), 20.0)

    def test_size_words(self):
        self.assertEqual(b.parse_max_pet_kg("소형"), 10.0)
        self.assertEqual(b.parse_max_pet_kg("소형(안을 수 있는 크기)"), 10.0)
        self.assertEqual(b.parse_max_pet_kg("소형/중형"), 25.0)
        self.assertEqual(b.parse_max_pet_kg("소형/대형"), 999.0)
        self.assertEqual(b.parse_max_pet_kg("대형"), 999.0)

    def test_unknown(self):
        for t in (None, "", "고양이", "8kg이상", "15kg 이상", "6~18kg", "25~30kg", "말, 소, 염소",
                  "개, 고양이", "포유류 특수동물", "해양동물"):
            self.assertIsNone(b.parse_max_pet_kg(t), t)


class NormalizeSidoTest(unittest.TestCase):
    def test_renames_only_leading_token(self):
        self.assertEqual(b.normalize_sido("강원도 강릉시 가작로 275"), "강원특별자치도 강릉시 가작로 275")
        self.assertEqual(b.normalize_sido("전라북도 전주시 덕진구 추탄로 50"), "전북특별자치도 전주시 덕진구 추탄로 50")
        self.assertEqual(b.normalize_sido("광주광역시 북구 대천로 119-2"), "전남광주통합특별시 북구 대천로 119-2")
        self.assertEqual(b.normalize_sido("전라남도 여수시 무선로 179"), "전남광주통합특별시 여수시 무선로 179")

    def test_keeps_current_names_and_blank(self):
        self.assertEqual(b.normalize_sido("강원특별자치도 속초시 중앙로 1"), "강원특별자치도 속초시 중앙로 1")
        self.assertEqual(b.normalize_sido("서울특별시 강남구 테헤란로 1"), "서울특별시 강남구 테헤란로 1")
        self.assertEqual(b.normalize_sido(""), "")
        self.assertEqual(b.normalize_sido(None), "")


class NameSortTest(unittest.TestCase):
    def test_clean_name(self):
        self.assertEqual(b.clean_name("(주) 세녹코리아"), "세녹코리아")
        self.assertEqual(b.clean_name("(주)커피빈코리아 몽촌토성역점"), "커피빈코리아 몽촌토성역점")
        self.assertEqual(b.clean_name("주식회사 더홈카페 1"), "더홈카페 1")
        self.assertEqual(b.clean_name("㈜엠게임"), "엠게임")
        self.assertEqual(b.clean_name("멍더쿠 (주)"), "멍더쿠")
        self.assertEqual(b.clean_name("1004 약국"), "1004 약국")
        self.assertEqual(b.clean_name("(주)"), "(주)")  # 비면 원문 유지

    def test_sort_key_buckets(self):
        keys = sorted(map(b.sort_key, ["1004 약국", "38 COFFEE", "(주) 세녹코리아", "가온카페", "Always on", "生고기", "？물음표"]))
        self.assertEqual(
            # 앞쪽 기호·한자 등 비(한글/영문/숫자) 글자는 떼고 판정한다("？물음표" → 물음표, "生고기" → 고기)
            ["0가온카페", "0고기", "0물음표", "0세녹코리아", "1always on", "21004 약국", "238 coffee"],
            keys,
        )


class HelpersTest(unittest.TestCase):
    def test_yn(self):
        self.assertEqual(b.yn("Y"), 1)
        self.assertEqual(b.yn(" N "), 0)
        self.assertIsNone(b.yn(""))
        self.assertIsNone(b.yn(None))

    def test_normalize_name_and_near(self):
        self.assertEqual(b.normalize_name("(주)커피빈코리아 몽촌토성역점"), "커피빈코리아몽촌토성역점")
        self.assertEqual(b.normalize_name("카페 써니힐(1층)"), "카페써니힐")
        self.assertTrue(b.near(37.5, 127.0, 37.5010, 127.0))
        self.assertFalse(b.near(37.5, 127.0, 37.5020, 127.0))


class SameBuildingDupTest(unittest.TestCase):
    def test_core_name_strips_generic_words(self):
        self.assertEqual(b.core_name("24시 동대문 루시드 동물메디컬센터"), "동대문루시드")
        self.assertEqual(b.core_name("웰니스클리닉(청계천점)"), "웰니스클리닉청계천점")
        self.assertEqual(b.core_name("동물병원"), "")  # 일반어뿐이면 판정 안 함

    def test_same_or_prefix_is_duplicate(self):
        self.assertTrue(b.same_building_dup(b.core_name("그랜드동물병원"), b.core_name("그랜드24시동물병원")))
        self.assertTrue(b.same_building_dup(b.core_name("웰니스클리닉 청계천점"), b.core_name("웰니스클리닉")))
        self.assertTrue(b.same_building_dup(b.core_name("치료해주오 동물병원 중랑묵동점"), b.core_name("치료해 주오")))

    def test_shared_place_name_is_not_duplicate(self):
        # 지명만 겹치는 다른 병원: 앞부분이 아니거나 짧은 쪽이 3글자 미만
        self.assertFalse(b.same_building_dup(b.core_name("아이러브펫동물병원 신도림점"), b.core_name("신도림동물병원")))
        self.assertFalse(b.same_building_dup(b.core_name("대구동물메디컬센터"), b.core_name("대구24시 야간응급연합동물병원")))
        self.assertFalse(b.same_building_dup(b.core_name("꼬마동물병원"), b.core_name("초이스동물병원")))

    def test_address_key(self):
        self.assertEqual(b.address_key("부산광역시 금정구 장전온천천로 48, 부산대지하철역 1층 (장전동)"),
                         b.address_key("부산광역시  금정구 장전온천천로 48"))
        self.assertEqual(b.address_key("강원도 춘천시 중앙로 1 (2층)"), "강원특별자치도 춘천시 중앙로 1")
        self.assertEqual(b.address_key(None), "")

    def test_same_building_dup_pharmacy(self):
        def dup(x, y):
            return b.same_building_dup(b.core_name(x, "PHARMACY"), b.core_name(y, "PHARMACY"), "PHARMACY")
        # 체인 접두어·'동물약국' 표기 차이
        self.assertTrue(dup("휴베이스 안녕약국", "안녕약국"))
        self.assertTrue(dup("메디팜빛고을약국", "빛고을약국"))
        self.assertTrue(dup("셀메드건강약국", "건강약국"))
        self.assertTrue(dup("대저 동물약국 혜유약국", "혜유약국"))
        self.assertTrue(dup("튼튼동물약국", "튼튼약국"))
        # 이름이 다른 이웃 약국은 묶지 않는다
        self.assertFalse(dup("봄약국", "지약국"))
        self.assertFalse(dup("튼튼약국", "세계로약국"))
        self.assertTrue(dup("조은온누리약국", "조은약국"))
        # 2글자 동네 이름으로 시작하는 다른 약국은 묶지 않는다
        self.assertFalse(dup("별내우리약국", "별내약국"))
        self.assertFalse(dup("삼산현대약국", "삼산 동물약국"))
        self.assertFalse(dup("반월당약국", "반월당경북약국"))
        # 병원 규칙은 그대로(뒷부분 일치 불인정)
        self.assertFalse(b.same_building_dup(b.core_name("아이러브펫신도림"), b.core_name("신도림동물병원")))
        self.assertTrue(b.pharmacy_alias_dup("부평 동물약국"))
        self.assertFalse(b.pharmacy_alias_dup("새정성약국"))



class FtsGoldenTest(unittest.TestCase):
    """앱 PlaceFtsTest 와 같은 골든(tools/fts_golden.json)을 공유한다 — 두 구현이 갈리면 둘 중 하나가 실패한다."""

    def test_matches_shared_golden(self):
        path = os.path.join(os.path.dirname(__file__), "fts_golden.json")
        with open(path, encoding="utf-8") as f:
            cases = json.load(f)["cases"]
        self.assertGreater(len(cases), 5)
        for c in cases:
            self.assertEqual(c["index"], b.fts_index(c["input"]), c["note"])



def place(pid, name, lat, lng, category="CAFE", road=""):
    return {"id": pid, "name": name, "category": category, "road": road, "lat": lat, "lng": lng}


class CarryForwardIdsTest(unittest.TestCase):
    """장소 id 안정화: 다시 만든 DB 에서 같은 장소는 이전 id 를 물려받는다."""

    def run_cf(self, current, previous):
        mapping, stats = b.carry_forward_ids(current, previous)
        self.assertEqual(len(set(mapping.values())), len(mapping), "최종 id 가 겹친다")
        return mapping, stats

    def test_same_id_is_kept(self):
        mapping, stats = self.run_cf([place("a", "행복카페", 37.5, 127.0)], [place("a", "행복카페", 37.5, 127.0)])
        self.assertEqual({"a": "a"}, mapping)
        self.assertEqual(1, stats["exact"])

    def test_name_cleanup_or_regeocode_keeps_id(self):
        # 법인 표기 정제(v9)·좌표 표기/지오코딩 변화로 원문 id 가 바뀌어도 같은 곳이다
        prev = [place("(주)행복카페_37.5_127.0", "(주)행복카페", 37.5, 127.0),
                place("멍멍약국_37.6_127.1", "멍멍약국", 37.6, 127.1, "PHARMACY")]
        cur = [place("행복카페_37.5000000_127.0000000", "행복카페", 37.5, 127.0),
               place("멍멍약국_37.6007_127.1", "멍멍약국", 37.6007, 127.1, "PHARMACY")]  # 약 78m 이동
        mapping, stats = self.run_cf(cur, prev)
        self.assertEqual("(주)행복카페_37.5_127.0", mapping["행복카페_37.5000000_127.0000000"])
        self.assertEqual("멍멍약국_37.6_127.1", mapping["멍멍약국_37.6007_127.1"])
        self.assertEqual(2, stats["near"])

    def test_far_move_with_same_address_keeps_id(self):
        prev = [place("p", "행복카페", 37.5, 127.0, road="서울특별시 강남구 테헤란로 1, 2층")]
        cur = [place("c", "행복카페", 37.51, 127.0, road="서울특별시 강남구 테헤란로 1")]  # 약 1.1km
        mapping, stats = self.run_cf(cur, prev)
        self.assertEqual("p", mapping["c"])
        self.assertEqual(1, stats["address"])

    def test_hospital_label_change_in_same_building_keeps_id(self):
        prev = [place("p", "24시 루시드 동물메디컬센터", 37.5, 127.0, "HOSPITAL")]
        cur = [place("c", "루시드 동물메디컬센터", 37.5001, 127.0, "HOSPITAL")]  # 약 11m
        mapping, stats = self.run_cf(cur, prev)
        self.assertEqual("p", mapping["c"])
        self.assertEqual(1, stats["building"])

    def test_building_rule_is_only_for_hospitals_and_pharmacies(self):
        prev = [place("p", "24시 루시드카페", 37.5, 127.0, "CAFE")]
        cur = [place("c", "루시드카페", 37.5001, 127.0, "CAFE")]
        mapping, _ = self.run_cf(cur, prev)
        self.assertEqual("c", mapping["c"])

    def test_previous_id_is_given_to_the_closest_only(self):
        prev = [place("p", "행복카페", 37.5, 127.0)]
        cur = [place("far", "행복카페", 37.5010, 127.0),   # 약 111m
               place("close", "행복카페", 37.5002, 127.0)]  # 약 22m
        mapping, stats = self.run_cf(cur, prev)
        self.assertEqual("p", mapping["close"])
        self.assertEqual("far", mapping["far"])
        self.assertEqual(1, stats["new"])

    def test_different_place_with_same_name_gets_new_id(self):
        prev = [place("p", "행복카페", 37.5, 127.0, road="서울 A로 1")]
        cur = [place("c", "행복카페", 35.1, 129.0, road="부산 B로 2")]
        mapping, stats = self.run_cf(cur, prev)
        self.assertEqual("c", mapping["c"])
        self.assertEqual(1, stats["new"])


class BuildMainIdStabilityTest(unittest.TestCase):
    """CSV → DB 를 두 번 만든다: 두 번째는 상호 표기와 좌표가 바뀌었어도 덮어쓰는 이전 DB 의 id 를 유지한다."""

    HEADER = ["시설명", "카테고리1", "카테고리3", "위도", "경도", "도로명주소", "지번주소", "반려동물 동반 가능정보"]

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.out = os.path.join(self.dir, "out.db")

    def tearDown(self):
        import shutil
        shutil.rmtree(self.dir)

    def write_csv(self, rows):
        path = os.path.join(self.dir, "in.csv")
        with open(path, "w", encoding="utf-8", newline="") as f:
            w = csv.writer(f)
            w.writerow(self.HEADER)
            w.writerows(rows)
        return path

    def build(self, rows, *extra):
        argv = ["build_db.py", "--data-date=2026-11-01", *extra, self.write_csv(rows), self.out]
        old, sys.argv = sys.argv, argv
        try:
            with contextlib.redirect_stdout(io.StringIO()):
                b.main()
        finally:
            sys.argv = old
        with sqlite3.connect(self.out) as db:
            ids = dict(db.execute("SELECT name, id FROM places"))
            fts = db.execute("SELECT COUNT(*) FROM places JOIN places_fts ON places.rowid = places_fts.docid").fetchone()[0]
        return ids, fts

    def test_rebuild_keeps_ids_of_same_places(self):
        first, _ = self.build([
            ["(주)행복카페", "", "카페", "37.5", "127.0", "서울특별시 강남구 테헤란로 1", "", "Y"],
            ["멍멍공원", "", "공원", "37.6", "127.1", "서울특별시 노원구 공원로 2", "", "Y"],
        ])
        second, fts = self.build([
            ["행복카페", "", "카페", "37.50001", "127.00001", "서울특별시 강남구 테헤란로 1", "", "Y"],  # 정제·재지오코딩
            ["멍멍공원", "", "공원", "37.6", "127.1", "서울특별시 노원구 공원로 2", "", "Y"],
            ["새로생긴카페", "", "카페", "37.7", "127.2", "서울특별시 도봉구 새길 3", "", "Y"],
        ])
        self.assertEqual(first["행복카페"], second["행복카페"])
        self.assertEqual(first["멍멍공원"], second["멍멍공원"])
        self.assertEqual("새로생긴카페_37.7_127.2", second["새로생긴카페"])
        self.assertEqual(3, fts)  # FTS 색인도 바뀐 id 의 행과 그대로 붙어 있다

    def meta(self):
        with sqlite3.connect(self.out) as db:
            return dict(db.execute("SELECT key, value FROM meta"))

    def test_meta_records_date_and_revision(self):
        row = ["행복카페", "", "카페", "37.5", "127.0", "", "", "Y"]
        self.build([row])
        self.assertEqual(("2026-11-01", "1"), (self.meta()["data_date"], self.meta()["data_revision"]))
        self.build([row], "--data-revision=3")
        self.assertEqual("3", self.meta()["data_revision"])

    def test_bad_revision_is_rejected(self):
        for value in ("--data-revision=0", "--data-revision=둘", "--data-revision"):
            with self.assertRaises(SystemExit, msg=value):
                self.build([["행복카페", "", "카페", "37.5", "127.0", "", "", "Y"]], value)

    def test_previous_none_disables_carry_forward(self):
        self.build([["(주)행복카페", "", "카페", "37.5", "127.0", "", "", "Y"]])
        second, _ = self.build([["행복카페", "", "카페", "37.50001", "127.0", "", "", "Y"]], "--previous=none")
        self.assertEqual("행복카페_37.50001_127.0", second["행복카페"])

class CleanContactTest(unittest.TestCase):
    def test_placeholder_phone_is_blanked(self):
        for phone in ("031-000-0000", "031-0000-0000", "02-0000-0004", "055-00-0000", "051000000"):
            self.assertIsNone(b.clean_phone(phone), phone)

    def test_real_phone_is_kept(self):
        for phone in ("055-759-0000", "02-2674-0000", "02-3494-0075", "0507-1379-5265", "1588-0000", "02022088"):
            self.assertEqual(b.clean_phone(phone), phone)
        self.assertIsNone(b.clean_phone(None))

    def test_homepage_keeps_first_of_several(self):
        self.assertEqual(b.clean_homepage("http://www.catage.co.kr, http://cafe.naver.com/a/1"), "http://www.catage.co.kr")
        self.assertEqual(b.clean_homepage("https://blog.naver.com/a https://b.co.kr/"), "https://blog.naver.com/a")

    def test_homepage_repairs_typos(self):
        self.assertEqual(b.clean_homepage("http:// cuzpet.wdw.kr"), "http://cuzpet.wdw.kr")
        self.assertEqual(b.clean_homepage("https://hailah.t istory.com/"), "https://hailah.tistory.com/")
        self.assertEqual(b.clean_homepage("http//hueree.com"), "http://hueree.com")
        self.assertEqual(b.clean_homepage("http:///blog.naver.com/8808sky"), "http://blog.naver.com/8808sky")
        self.assertEqual(b.clean_homepage("http://sma.sbculture.or.kr/,"), "http://sma.sbculture.or.kr/")
        self.assertEqual(b.clean_homepage("낙동강체육공원 (gumisports.or.kr)"), "gumisports.or.kr")

    def test_homepage_several_values_without_scheme_keeps_first(self):
        self.assertEqual(b.clean_homepage("www.mmca.go.kr, www.facebook.com/MMCAKorea, tv.naver.com/mmca"), "www.mmca.go.kr")
        self.assertEqual(b.clean_homepage("http://a.com, 예약: 010-1234-5678"), "http://a.com")

    def test_homepage_trailing_note_is_dropped(self):
        self.assertEqual(b.clean_homepage("https://a.com/123 (네이버)"), "https://a.com/123")
        self.assertEqual(b.clean_homepage("www.a.com 예약문의 010"), "www.a.com")

    def test_homepage_comma_typo_in_host_becomes_dot(self):
        self.assertEqual(b.clean_homepage("www,e-musictour.com"), "www.e-musictour.com")
        self.assertEqual(b.clean_homepage("http://www.jincheon,go.kr"), "http://www.jincheon.go.kr")
        self.assertEqual(b.clean_homepage("kbeautymeseum,org"), "kbeautymeseum.org")

    def test_homepage_comma_inside_url_is_kept(self):
        url = "http://www.cha.go.kr/View.jsp?mc=NS_04&VdkVgwKey=15,00470000,33"
        self.assertEqual(b.clean_homepage(url), url)

    def test_homepage_account_name_is_not_an_address(self):
        self.assertIsNone(b.clean_homepage("인스타그램 @abc.def"))
        self.assertIsNone(b.clean_homepage("매달2,4번째 일요일"))
        self.assertEqual(b.clean_homepage("https://band.us/@top10"), "https://band.us/@top10")

    def test_homepage_that_is_not_an_address_is_blanked(self):
        for value in ("about:blank#blocked", "매달2,4번째 일요일", "http://mikakorea"):
            self.assertIsNone(b.clean_homepage(value), value)

    def test_valid_homepage_is_untouched(self):
        for value in ("www.ganghwa.go.kr", "http://www.견생냥품.com/", "http://별이와콩이.jdweb.kr",
                      "http://www.cha.go.kr/View.jsp?mc=NS_04&VdkVgwKey=15,00470000,33", "blog.naver.com/gana5566"):
            self.assertEqual(b.clean_homepage(value), value)



class RenamedPlaceTest(unittest.TestCase):
    """같은 전화번호가 뒤 파일(인허가)에 다른 이름으로 나오면 상호가 바뀐 같은 곳이다 — 앞 장소의 이름만 바꾼다."""

    HEADER = ["시설명", "카테고리1", "카테고리3", "위도", "경도", "도로명주소", "전화번호", "입장 가능 동물 크기",
              "반려동물 동반 가능정보"]

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.out = os.path.join(self.dir, "out.db")

    def tearDown(self):
        import shutil
        shutil.rmtree(self.dir)

    def build(self, *files):
        paths = []
        for n, rows in enumerate(files):
            path = os.path.join(self.dir, f"in{n}.csv")
            with open(path, "w", encoding="utf-8", newline="") as f:
                w = csv.writer(f)
                w.writerow(self.HEADER)
                w.writerows(rows)
            paths.append(path)
        old, sys.argv = sys.argv, ["build_db.py", "--data-date=2026-11-01", "--previous=none", *paths, self.out]
        try:
            with contextlib.redirect_stdout(io.StringIO()):
                b.main()
        finally:
            sys.argv = old
        with sqlite3.connect(self.out) as db:
            return db.execute("SELECT name, id, allowedPetSize, sortKey FROM places ORDER BY name").fetchall()

    @staticmethod
    def hospital(name, lat=37.5, lng=127.0, phone="02-549-0275", size="", road="서울특별시 강남구 도산대로 213"):
        return [name, "반려의료", "동물병원", str(lat), str(lng), road, phone, size, "Y"]

    MOVED_ROAD = "서울특별시 강남구 압구정로 100"  # 옮겨 간 자리(약 1.1km) — 주소가 같으면 이름·주소 중복으로 먼저 걸린다

    def test_renamed_place_keeps_id_and_pet_info_under_new_name(self):
        places = self.build([self.hospital("24시 스마트동물병원", size="모두 가능")],
                            [self.hospital("시그니처 동물의료센터", lat=37.5001)])
        self.assertEqual(1, len(places))
        name, pid, size, sort = places[0]
        self.assertEqual("시그니처 동물의료센터", name)
        self.assertEqual("24시 스마트동물병원_37.5_127.0", pid)  # 즐겨찾기·공유 링크가 이어진다
        self.assertEqual("모두 가능", size)
        self.assertEqual(b.sort_key("시그니처 동물의료센터"), sort)

    def test_new_name_is_searchable(self):
        self.build([self.hospital("24시 스마트동물병원")], [self.hospital("시그니처 동물의료센터")])
        with sqlite3.connect(self.out) as db:
            hit = db.execute("SELECT COUNT(*) FROM places_fts WHERE places_fts MATCH ?",
                             (b.fts_index("시그니처"),)).fetchone()[0]
        self.assertEqual(1, hit)

    def test_both_names_active_in_later_file_are_two_places(self):
        # 같은 건물의 병원과 부설 센터처럼 두 이름이 인허가에 모두 영업 중이면 상호 변경이 아니다
        places = self.build([self.hospital("리본동물의료센터")],
                            [self.hospital("리본동물의료센터"), self.hospital("리본동물영상센터", lat=37.5001)])
        self.assertEqual(["리본동물영상센터", "리본동물의료센터"], [p[0] for p in places])

    def test_same_phone_far_away_is_another_place(self):
        places = self.build([self.hospital("가온동물병원")], [self.hospital("가온동물의료센터", lat=37.51)])
        self.assertEqual(2, len(places))

    def test_same_phone_within_one_file_is_left_alone(self):
        places = self.build([self.hospital("21세기동물병원"), self.hospital("한솔동물병원", lat=37.5001)])
        self.assertEqual(2, len(places))

    def test_shared_hotline_is_not_a_rename(self):
        places = self.build([self.hospital("체인동물병원 강남점", phone="1588-1234")],
                            [self.hospital("다른동물병원", lat=37.5001, phone="1588-1234")])
        self.assertEqual(2, len(places))

    def test_other_categories_are_not_merged_by_phone(self):
        cafe = ["행복카페", "반려동물식당카페", "카페", "37.5", "127.0", "서울특별시 강남구 도산대로 213", "02-549-0275", "", "Y"]
        other = ["다른카페", "반려동물식당카페", "카페", "37.5001", "127.0", "서울특별시 강남구 도산대로 213", "02-549-0275", "", "Y"]
        self.assertEqual(2, len(self.build([cafe], [other])))

    def test_relocated_place_keeps_id_and_pet_info_at_new_location(self):
        # 기본 데이터셋의 옛 자리 + 인허가의 새 자리(약 1.1km) — 같은 이름·같은 전화면 이전한 같은 곳
        places = self.build([self.hospital("고운동물병원", size="모두 가능")],
                            [self.hospital("고운동물병원", lat=37.51, road=self.MOVED_ROAD)])
        self.assertEqual(1, len(places))
        name, pid, size, _ = places[0]
        self.assertEqual("고운동물병원_37.5_127.0", pid)  # 즐겨찾기·공유 링크가 이어진다
        self.assertEqual("모두 가능", size)
        with sqlite3.connect(self.out) as db:
            self.assertEqual((self.MOVED_ROAD, 37.51),
                             db.execute("SELECT roadAddress, lat FROM places").fetchone())

    def test_same_name_and_phone_at_both_spots_in_later_file_are_two_places(self):
        # 인허가에 두 자리 모두 영업 중이면 번호를 함께 쓰는 두 지점이다 — 옮기지 않는다
        places = self.build([self.hospital("고운동물병원")],
                            [self.hospital("고운동물병원"), self.hospital("고운동물병원", lat=37.51, road=self.MOVED_ROAD)])
        self.assertEqual(2, len(places))

    def test_same_name_far_away_with_another_phone_is_another_place(self):
        places = self.build([self.hospital("고운동물병원")],
                            [self.hospital("고운동물병원", lat=37.51, phone="02-555-1234", road=self.MOVED_ROAD)])
        self.assertEqual(2, len(places))

    def test_same_name_and_phone_far_apart_within_one_file_is_left_alone(self):
        places = self.build([self.hospital("고운동물병원"), self.hospital("고운동물병원", lat=37.51, road=self.MOVED_ROAD)])
        self.assertEqual(2, len(places))

    def test_name_variant_keeps_the_earlier_name(self):
        # 표기만 다른 이름이면 인허가 등록명으로 바꾸지 않는다 — 중복으로만 뺀다
        places = self.build([self.hospital("VI센트럴동물병원")], [self.hospital("센트럴", lat=37.5001)])
        self.assertEqual(["VI센트럴동물병원"], [p[0] for p in places])

    def test_name_variant(self):
        self.assertTrue(b.name_variant("VI센트럴동물병원", "센트럴"))
        self.assertTrue(b.name_variant("풍산사랑약국 이마트 풍산점", "풍산사랑약국", "PHARMACY"))
        self.assertTrue(b.name_variant("24시 일산우리 동물의료센터", "24일산우리동물병원"))
        self.assertTrue(b.name_variant("3층엔 참약국", "참약국", "PHARMACY"))  # 한 글자 이름도 통째로 들어 있으면 변형
        self.assertTrue(b.name_variant("휴베이스 수약국", "수약국", "PHARMACY"))
        self.assertFalse(b.name_variant("성남다온동물병원", "래온동물병원"))
        self.assertFalse(b.name_variant("코끼리 동물병원", "아빠와 동물병원"))
        self.assertFalse(b.name_variant("키다리약국", "송약국", "PHARMACY"))
        self.assertFalse(b.name_variant("동물병원", "센트럴"))  # 일반어뿐인 이름은 비교할 것이 없다

    def test_phone_key(self):
        self.assertEqual("025490275", b.phone_key("02-549-0275"))
        self.assertEqual("", b.phone_key("1588-1234"))
        self.assertEqual("", b.phone_key(None))
        self.assertEqual("", b.phone_key("549-0275"))



class DistrictModernizerTest(unittest.TestCase):
    """2026 구 개편: 새 구가 붙은 주소에서 동 → 구를 배워 옛 이름 주소에 적용한다."""

    def setUp(self):
        m = self.m = b.DistrictModernizer()
        m.learn("인천광역시 서해구 청라루비로 93", "인천광역시 서해구 청라동 152-9", 37.530, 126.650)
        m.learn("인천광역시 서해구 가정로 1", "인천광역시 서해구 가정동 1", 37.525, 126.675)
        m.learn("인천광역시 서해구 석남로 1", "인천광역시 서해구 석남동 1", 37.505, 126.675)
        m.learn("인천광역시 검단구 원당대로 1", "인천광역시 검단구 원당동 1", 37.590, 126.700)
        m.learn("인천광역시 검단구 당하로 1", "인천광역시 검단구 당하동 1", 37.585, 126.680)
        m.learn("인천광역시 검단구 불로로 1", "인천광역시 검단구 불로동 1", 37.600, 126.710)
        m.learn("인천광역시 영종구 하늘중앙로 1", "인천광역시 영종구 중산동 1", 37.490, 126.560)
        m.learn("인천광역시 제물포구 신포로 1", "인천광역시 제물포구 신포동 1", 37.472, 126.625)
        m.learn("경기도 화성시 동탄구 동탄대로14길 6-34", "경기도 화성시 동탄구 여울동 1036-15", 37.20, 127.10)
        m.learn("경기도 화성시 만세구 향남읍 행정중앙로 1", "", 37.13, 126.92)

    def test_renamed_by_lot_address_dong(self):
        self.assertEqual(
            ("인천광역시 서해구 청라커낼로260번길 27", "인천광역시 서해구 청라동 157-21"),
            self.m.apply("인천광역시 서구 청라커낼로260번길 27", "인천광역시 서구 청라동 157-21", 37.531, 126.651))
        self.assertEqual("인천광역시 검단구 발산로 41",
                         self.m.apply("인천광역시 서구 발산로 41", "인천광역시 서구 원당동 1043-9", 37.59, 126.70)[0])

    def test_dong_in_parentheses_when_no_lot_address(self):
        self.assertEqual("인천광역시 영종구 영종대로 1 (중산동, 상가)",
                         self.m.apply("인천광역시 중구 영종대로 1 (중산동, 상가)", "", None, None)[0])

    def test_single_candidate_needs_no_evidence(self):
        self.assertEqual(("인천광역시 제물포구 송림로 102", "인천광역시 제물포구 송림동 1"),
                         self.m.apply("인천광역시 동구 송림로 102", "인천광역시 동구 송림동 1", None, None))

    def test_new_city_district_is_inserted(self):
        self.assertEqual(
            ("경기도 화성시 동탄구 동탄반석로 156", "경기도 화성시 동탄구 여울동 93-9"),
            self.m.apply("경기도 화성시 동탄반석로 156", "경기도 화성시 여울동 93-9", 37.2, 127.1))
        # 읍·면은 도로명주소에 그대로 있다
        self.assertEqual("경기도 화성시 만세구 향남읍 행정죽전로1길 25",
                         self.m.apply("경기도 화성시 향남읍 행정죽전로1길 25", "", None, None)[0])

    def test_unknown_dong_follows_unanimous_neighbours(self):
        # 배운 적 없는 동: 가장 가까운 세 곳이 모두 검단구
        self.assertEqual("인천광역시 검단구 단봉로 1",
                         self.m.apply("인천광역시 서구 단봉로 1", "인천광역시 서구 오류동 1", 37.592, 126.695)[0])

    def test_unknown_dong_between_two_districts_is_left_alone(self):
        road = "인천광역시 서구 경계로 1"
        self.assertEqual(road, self.m.apply(road, "인천광역시 서구 모르는동 1", 37.555, 126.675)[0])
        self.assertEqual(1, self.m.stats["unknown"])

    def test_far_from_any_known_place_is_left_alone(self):
        road = "인천광역시 서구 먼길 1"
        self.assertEqual(road, self.m.apply(road, "", 38.5, 126.7)[0])

    def test_one_address_already_new_fixes_the_other(self):
        self.assertEqual(("인천광역시 서해구 새길 1", "인천광역시 서해구 모르는동 1"),
                         self.m.apply("인천광역시 서해구 새길 1", "인천광역시 서구 모르는동 1", None, None))

    def test_other_regions_and_new_names_are_untouched(self):
        for road, lot in (("서울특별시 중구 을지로 1", "서울특별시 중구 을지로1가 1"),
                          ("부산광역시 서구 구덕로 1", "부산광역시 서구 토성동 1"),
                          ("인천광역시 서해구 청라루비로 93", "인천광역시 서해구 청라동 152-9"),
                          ("경기도 화성시 동탄구 동탄대로 1", "")):
            self.assertEqual((road, lot), self.m.apply(road, lot, 37.5, 126.9))

    def test_same_building_under_old_and_new_names_shares_address_key(self):
        old = self.m.apply("인천광역시 서구 청라커낼로260번길 27", "인천광역시 서구 청라동 157-21", 37.531, 126.651)[0]
        self.assertEqual(b.address_key(old), b.address_key("인천광역시 서해구 청라커낼로260번길 27, 청라한신 3층"))

if __name__ == "__main__":
    unittest.main()
