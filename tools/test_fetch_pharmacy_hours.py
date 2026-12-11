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
        self.assertEqual(ph.format_hours(i), ("월~금 09:00~18:00", "매주 일요일, 법정공휴일"))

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

    def test_bad_phone_is_ignored(self):
        rows = [target()]
        ph.enrich(rows, [info(tel="-", **self.HOURS)])
        self.assertEqual(rows[0]["전화번호"], "")


if __name__ == "__main__":
    unittest.main()
