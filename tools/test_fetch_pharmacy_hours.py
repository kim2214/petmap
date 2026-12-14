import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import fetch_pharmacy_hours as ph  # noqa: E402


def info(name="행복약국", addr="서울특별시 종로구 종로 1, 1층 (종로1가)", lat=37.5700, lng=126.9800, tel="02-123-4567", **times):
    row = {"hpid": "C1", "name": name, "addr": addr, "tel": tel, "lat": str(lat), "lng": str(lng)}
    for d in range(1, 9):
        row[f"t{d}s"], row[f"t{d}c"] = times.get(f"d{d}", ("", ""))
    return row


def weekdays(start, close):
    return {f"d{d}": (start, close) for d in range(1, 6)}


def target(name="행복약국", road="서울특별시 종로구 종로 1, 1층 (종로1가)", lat=37.5700, lng=126.9800, **extra):
    row = {"시설명": name, "도로명주소": road, "위도": str(lat), "경도": str(lng), "전화번호": "", "운영시간": "", "휴무일": ""}
    row.update(extra)
    return row


class FormatHoursTest(unittest.TestCase):
    def test_weekdays_and_saturday(self):
        i = info(**weekdays("0900", "1900"), d6=("0900", "1400"))
        self.assertEqual(ph.format_hours(i), ("월~금 09:00~19:00, 토 09:00~14:00", "매주 일요일, 법정공휴일"))

    def test_weekdays_only_lists_both_closed_days(self):
        self.assertEqual(ph.format_hours(info(**weekdays("0900", "1800"))), ("월~금 09:00~18:00", "매주 토, 일, 법정공휴일"))

    def test_same_hours_every_day(self):
        every = {f"d{d}": ("0900", "2200") for d in range(1, 9)}
        self.assertEqual(ph.format_hours(info(**every)), ("매일 09:00~22:00", ""))

    def test_holiday_hours_get_their_own_segment(self):
        i = info(**weekdays("0900", "1900"), d8=("1000", "1500"))
        self.assertEqual(ph.format_hours(i), ("월~금 09:00~19:00, 법정공휴일 10:00~15:00", "매주 토, 일"))

    def test_always_open_matches_app_24h_filter(self):
        every = {f"d{d}": ("0000", "2400") for d in range(1, 9)}
        self.assertEqual(ph.format_hours(info(**every))[0], "매일 00:00~24:00")

    def test_past_midnight(self):
        self.assertEqual(ph.day_range("1800", "2500"), "18:00~25:00")
        self.assertEqual(ph.day_range("2200", "0200"), "22:00~26:00")

    def test_separate_day_in_the_middle(self):
        times = weekdays("0900", "1900")
        times["d3"] = ("0900", "1300")
        self.assertEqual(ph.format_hours(info(**times))[0], "월~화 09:00~19:00, 수 09:00~13:00, 목~금 09:00~19:00")

    def test_unreadable_day_is_unknown_not_closed(self):
        i = info(**weekdays("0900", "1800"), d6=("900", "13"))
        # 빼 버리면 앱이 토요일을 영업 종료로 판정한다 — "변동" 은 앱이 판단 불가로 읽는 표기
        self.assertEqual(ph.format_hours(i), ("월~금 09:00~18:00, 토 변동", "매주 일요일, 법정공휴일"))

    def test_consecutive_unknown_days_are_grouped(self):
        times = weekdays("0900", "1800")
        times["d2"] = times["d3"] = ("0900", "0900")
        self.assertEqual(ph.format_hours(info(**times))[0], "월 09:00~18:00, 화~수 변동, 목~금 09:00~18:00")

    def test_only_unknown_days_is_no_information(self):
        self.assertEqual(ph.format_hours(info(d1=("0900", "0900"))), ("", ""))

    def test_implausible_overnight_is_unknown(self):
        self.assertIsNone(ph.day_range("1900", "1600"))  # 19:00~40:00 이 되던 값
        self.assertIsNone(ph.day_range("0900", "2900"))  # 19시를 잘못 적은 값
        self.assertIsNone(ph.day_range("0900", "0800"))
        self.assertEqual(ph.day_range("0900", "0100"), "09:00~25:00")  # 심야 약국
        self.assertEqual(ph.day_range("0900", "2500"), "09:00~25:00")
        self.assertEqual(ph.day_range("2000", "0730"), "20:00~31:30")
        self.assertEqual(ph.day_range("0600", "3000"), "06:00~30:00")  # 꼬박 24시간
        self.assertEqual(ph.day_range("0830", "2800"), "08:30~28:00")  # 새벽 4시까지 여는 약국
        self.assertEqual(ph.day_range("1930", "0900"), "19:30~33:00")  # 밤샘 약국
        self.assertIsNone(ph.day_range("1930", "1400"))  # 다음 날 오후에 닫는 약국은 없다
        i = info(**weekdays("0930", "1930"), d6=("1900", "1600"))
        self.assertEqual(ph.format_hours(i)[0], "월~금 09:30~19:30, 토 변동")

    def test_no_times_at_all(self):
        self.assertEqual(ph.format_hours(info()), ("", ""))
        self.assertIsNone(ph.day_range("0900", "0900"))


class EnrichTest(unittest.TestCase):
    HOURS = weekdays("0900", "1800")

    def test_fills_blank_fields(self):
        rows = [target()]
        stats = ph.enrich(rows, [info(**self.HOURS)])
        self.assertEqual(rows[0]["운영시간"], "월~금 09:00~18:00")
        self.assertEqual(rows[0]["휴무일"], "매주 토, 일, 법정공휴일")
        self.assertEqual(rows[0]["전화번호"], "02-123-4567")
        self.assertEqual((stats["matched"], stats["hours"], stats["phone"]), (1, 1, 1))

    def test_keeps_existing_values(self):
        rows = [target(**{"운영시간": "매일 10:00~20:00", "전화번호": "021112222"})]
        ph.enrich(rows, [info(**self.HOURS)])
        self.assertEqual(rows[0]["운영시간"], "매일 10:00~20:00")
        self.assertEqual(rows[0]["휴무일"], "")
        self.assertEqual(rows[0]["전화번호"], "021112222")

    def test_other_pharmacy_in_same_building_is_not_used(self):
        rows = [target(name="반월당약국")]
        ph.enrich(rows, [info(name="반월당경북약국", **self.HOURS)])
        self.assertEqual(rows[0]["운영시간"], "")

    def test_registered_as_animal_pharmacy_matches_plain_name(self):
        rows = [target(name="행복동물약국")]
        ph.enrich(rows, [info(**self.HOURS)])
        self.assertEqual(rows[0]["운영시간"], "월~금 09:00~18:00")

    def test_same_name_far_away_is_not_used(self):
        rows = [target(road="서울특별시 종로구 다른길 9")]
        ph.enrich(rows, [info(lat=37.5800, **self.HOURS)])
        self.assertEqual(rows[0]["운영시간"], "")

    def test_same_name_and_address_beyond_150m(self):
        rows = [target()]
        ph.enrich(rows, [info(lat=37.5720, **self.HOURS)])
        self.assertEqual(rows[0]["운영시간"], "월~금 09:00~18:00")

    def test_two_candidates_in_one_building_are_ambiguous(self):
        rows = [target(name="메디팜행복약국", road="")]
        ph.enrich(rows, [info(**self.HOURS), info(name="팜행복약국", **self.HOURS)])
        self.assertEqual(rows[0]["운영시간"], "")

    def test_address_match_wins_over_nearer_same_name(self):
        # 약국 정보의 좌표가 틀려 다른 도시의 같은 이름 약국이 바로 옆에 찍힌 경우(안양 ← 오산)
        rows = [target(road="경기도 안양시 동안구 평촌대로217번길 27, 백두프라자 1층 108호 (호계동)", 전화번호="031-381-8864")]
        wrong = info(addr="경기도 오산시 죽담안로 38-15, 1층 103호 (궐동)", tel="070-4032-8864", d1=("0900", "1800"))
        right = info(addr="경기 안양시 동안구 평촌대로217번길 27 1층 108호  (호계동)", lat=37.5712, tel="031-381-8864",
                     d1=("0800", "2200"))
        for infos in ([wrong, right], [right, wrong]):
            row = dict(rows[0])
            ph.enrich([row], infos)
            self.assertEqual(row["운영시간"], "월 08:00~22:00")

    def test_nearby_same_name_from_another_city_is_not_used(self):
        # 주소 일치 후보가 없어도, 시/군/구·도로명이 모두 다른 약국이 좌표상 옆에 있으면 받지 않는다
        rows = [target(road="경기도 안양시 동안구 평촌대로217번길 27 (호계동)", 전화번호="031-381-8864")]
        ph.enrich(rows, [info(addr="경기도 오산시 죽담안로 38-15 (궐동)", tel="070-4032-8864", **self.HOURS)])
        self.assertEqual(rows[0]["운영시간"], "")

    def test_same_phone_overrides_address_mismatch(self):
        rows = [target(road="경기도 안양시 동안구 평촌대로217번길 27 (호계동)", 전화번호="0313818864")]
        ph.enrich(rows, [info(addr="경기도 오산시 죽담안로 38-15 (궐동)", tel="031-381-8864", **self.HOURS)])
        self.assertEqual(rows[0]["운영시간"], "월~금 09:00~18:00")

    def test_neighbouring_number_is_same_pharmacy(self):
        rows = [target(road="서울특별시 광진구 능동로 288, 1층 (능동)")]
        ph.enrich(rows, [info(addr="서울특별시 광진구 능동로 290, 삼일빌딩 1층 (능동)", **self.HOURS)])
        self.assertEqual(rows[0]["운영시간"], "월~금 09:00~18:00")

    def test_renamed_district_still_matches_by_address(self):
        # 구 개편: 인허가는 새 이름(서해구), 약국 정보는 옛 이름(서구). 좌표가 150m 넘게 어긋나도 주소로 잇는다
        rows = [target(road="인천광역시 서해구 거북로 97, 1층 (석남동)")]
        ph.enrich(rows, [info(addr="인천광역시 서구 거북로 97, (석남동)", lat=37.5725, **self.HOURS)])
        self.assertEqual(rows[0]["운영시간"], "월~금 09:00~18:00")

    def test_same_road_and_number_in_another_city_is_not_used(self):
        rows = [target(road="경기도 수원시 팔달구 중앙로 10")]
        ph.enrich(rows, [info(addr="부산광역시 중구 중앙로 10", lat=35.1, lng=129.03, **self.HOURS)])
        self.assertEqual(rows[0]["운영시간"], "")

    def test_two_candidates_nearby_each_row_gets_its_own_address(self):
        # 같은 이름 약국 정보가 150m 안에 둘(청십자약국). 가까운 쪽이 아니라 주소가 같은 쪽을 쓴다
        rows = [target(road="인천광역시 남동구 호구포로 804, 101, 102호 (구월동)")]
        near_wrong = info(addr="인천광역시 동구 송림로 102, 1층 (송림동)", tel="032-761-9686", d1=("1000", "2100"))
        far_right = info(addr="인천광역시 남동구 호구포로 804, 101,102호 (구월동)", lat=37.5708, tel="032-466-0777",
                         d1=("0900", "2100"))
        ph.enrich(rows, [near_wrong, far_right])
        self.assertEqual((rows[0]["운영시간"], rows[0]["전화번호"]), ("월 09:00~21:00", "032-466-0777"))

    def test_duplicate_licence_rows_nearby_share_the_info(self):
        # 같은 약국이 옆 번지로 두 번 인허가된 행 — build_db 가 하나로 합치므로 둘 다 채운다
        rows = [target(road="서울특별시 광진구 능동로 288, 1층 (능동)"),
                target(road="서울특별시 광진구 능동로 290, 삼일빌딩 1층 (능동)", lat=37.5701)]
        ph.enrich(rows, [info(addr="서울특별시 광진구 능동로 290, 삼일빌딩 1층 (능동)", lat=37.5701, **self.HOURS)])
        self.assertEqual([r["운영시간"] for r in rows], ["월~금 09:00~18:00"] * 2)

    def test_info_taken_by_address_match_far_away_is_not_reused(self):
        # 약국 정보의 주소는 수성구로 옮겨 갔는데 좌표는 옛 자리(서구) — 서구에 남은 같은 이름 약국에는 붙이지 않는다
        old_site = target(name="메가타운약국", road="대구광역시 서구 와룡로 469 (이현동)", lat=35.8746, lng=128.5385)
        new_site = target(name="메가타운약국", road="대구광역시 수성구 무학로 144, 1층 (두산동)", lat=35.8298, lng=128.6247)
        moved = info(name="메가타운약국", addr="대구광역시 수성구 무학로 144, 1층 (두산동)", lat=35.8748, lng=128.5386, **self.HOURS)
        for rows in ([old_site, new_site], [new_site, old_site]):
            rows = [dict(r) for r in rows]
            ph.enrich(rows, [moved])
            self.assertEqual({r["도로명주소"][6:9]: r["운영시간"] for r in rows}, {"서구 ": "", "수성구": "월~금 09:00~18:00"})

    def test_lot_address_falls_back_to_name_and_distance(self):
        rows = [target(road="서울특별시 성동구 행당동 14-1")]
        ph.enrich(rows, [info(addr="서울특별시 성동구 사근동길 4, (행당동)", **self.HOURS)])
        self.assertEqual(rows[0]["운영시간"], "월~금 09:00~18:00")

    def test_road_key(self):
        key = ("종로구", "지봉로", "39-1")
        self.assertEqual(ph.road_key("서울특별시 종로구 지봉로 39-1 (창신동)"), key)
        self.assertEqual(ph.road_key("서울 종로구 지봉로 39-1   (창신동)"), key)
        self.assertEqual(ph.road_key("경기도 부천시 오정구 소사로 793, 1층"), ph.road_key("경기도 부천시 소사로 793, 1층 (원종동)"))
        self.assertEqual(ph.road_key("서울특별시 중구 남대문로7길 11, 태양빌딩"), ("중구", "남대문로7길", "11"))
        self.assertIsNone(ph.road_key("서울특별시 성동구 행당동 14-1"))
        self.assertIsNone(ph.road_key(""))

    def test_malformed_licence_phone_is_replaced(self):
        rows = [target(전화번호="02022088")]  # 자리가 빠진 번호
        stats = ph.enrich(rows, [info(tel="02-2088-1029", **self.HOURS)])
        self.assertEqual(rows[0]["전화번호"], "02-2088-1029")
        self.assertEqual(stats["phone_fixed"], 1)

    def test_phone_with_other_regions_area_code_is_replaced(self):
        # 종로구 약국들의 번호는 02 인데 이 약국만 052(울산) — 약국 정보의 02 번호로 바꾼다
        neighbours = [target(name=f"이웃약국{i}", lat=37.60 + i * 0.01, 전화번호=f"02-700-000{i}") for i in range(6)]
        rows = neighbours + [target(전화번호="052-244-1221")]
        ph.enrich(rows, [info(tel="02-313-2288", **self.HOURS)])
        self.assertEqual(rows[-1]["전화번호"], "02-313-2288")

    def test_plausible_but_different_phone_is_kept(self):
        # 꼴도 지역번호도 멀쩡하면 어느 쪽이 최신인지 알 수 없다 — 인허가 번호를 그대로 둔다
        neighbours = [target(name=f"이웃약국{i}", lat=37.60 + i * 0.01, 전화번호=f"02-700-000{i}") for i in range(6)]
        rows = neighbours + [target(전화번호="02-999-8888")]
        stats = ph.enrich(rows, [info(tel="02-313-2288", **self.HOURS)])
        self.assertEqual(rows[-1]["전화번호"], "02-999-8888")
        self.assertEqual(stats["phone_fixed"], 0)

    def test_wrong_phone_rules(self):
        self.assertTrue(ph.wrong_phone("02087032720", "032-123-4567", "032"))
        self.assertFalse(ph.wrong_phone("02-123-4567", "0212345678", "02"))          # 같은 번호
        self.assertFalse(ph.wrong_phone("02022088", "031-02-371-0052", "02"))         # 바꿀 번호도 깨짐
        self.assertFalse(ph.wrong_phone("010-1234-5678", "02-313-2288", "02"))        # 휴대전화는 지역이 없다
        self.assertFalse(ph.wrong_phone("1588-1234", "02-313-2288", "02"))            # 대표번호
        self.assertFalse(ph.wrong_phone("031-111-2222", "02-313-2288", None))         # 그 지역 번호를 모름
        self.assertFalse(ph.wrong_phone("031-111-2222", "033-313-2288", "02"))        # 약국 정보도 그 지역이 아님

    def test_bad_phone_is_ignored(self):
        rows = [target()]
        ph.enrich(rows, [info(tel="-", **self.HOURS)])
        self.assertEqual(rows[0]["전화번호"], "")


if __name__ == "__main__":
    unittest.main()
