package com.kimdev.petmap.domain.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

/**
 * 영업중 파서 테스트.
 * 기준 요일: 2024-06-24=월, 25=화, 26=수, 27=목, 28=금, 29=토, 30=일
 */
class OpeningHoursTest {

    private fun at(day: Int, hour: Int, min: Int = 0) = LocalDateTime.of(2024, 6, day, hour, min)

    @Test fun `매일 영업시간 내면 영업중`() {
        assertEquals(true, OpeningHours.isOpenNow("매일 10:00~22:00", null, at(24, 15)))
    }

    @Test fun `매일 영업시간 밖이면 종료`() {
        assertEquals(false, OpeningHours.isOpenNow("매일 10:00~22:00", null, at(24, 23)))
    }

    @Test fun `시간 형식 하이픈도 인식`() {
        assertEquals(true, OpeningHours.isOpenNow("10:00 - 21:00", null, at(24, 12)))
    }

    @Test fun `요일범위 - 평일 영업, 토요일은 종료`() {
        assertEquals(true, OpeningHours.isOpenNow("월~금 09:00~18:00", null, at(24, 10)))   // 월
        assertEquals(false, OpeningHours.isOpenNow("월~금 09:00~18:00", null, at(29, 10)))  // 토
    }

    @Test fun `복수 구간 - 토요일 별도 시간 적용`() {
        val ot = "월~금 09:00~19:00, 토 09:00~14:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(29, 10)))   // 토 10시 → 영업
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(29, 16)))  // 토 16시 → 종료
    }

    @Test fun `화부터 일까지 - 월요일은 종료`() {
        assertEquals(false, OpeningHours.isOpenNow("화~일 09:00~18:00", null, at(24, 10))) // 월
        assertEquals(true, OpeningHours.isOpenNow("화~일 09:00~18:00", null, at(25, 10)))  // 화
    }

    @Test fun `자정 넘김 영업시간`() {
        val ot = "매일 22:00~02:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(24, 23)))   // 23시
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(24, 1)))    // 01시
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(24, 12)))  // 12시
    }

    @Test fun `24시간 상시 연중 표기는 항상 영업`() {
        assertEquals(true, OpeningHours.isOpenNow("매일 00:00~24:00", null, at(24, 3)))
        assertEquals(true, OpeningHours.isOpenNow("24시간", null, at(24, 3)))
        assertEquals(true, OpeningHours.isOpenNow("상시 개방", null, at(24, 3)))
    }

    @Test fun `휴무 요일이면 종료`() {
        assertEquals(false, OpeningHours.isOpenNow("매일 10:00~22:00", "매주 일요일", at(30, 12))) // 일
        assertEquals(true, OpeningHours.isOpenNow("매일 10:00~22:00", "매주 일요일", at(24, 12)))  // 월
    }

    @Test fun `연중무휴는 휴무 없음`() {
        assertEquals(true, OpeningHours.isOpenNow("매일 10:00~22:00", "연중무휴", at(30, 12)))
    }

    @Test fun `휴무일에 복수 요일 - 토 일 포함`() {
        assertEquals(false, OpeningHours.isOpenNow("매일 10:00~22:00", "매주 토, 일", at(29, 12))) // 토
        assertEquals(false, OpeningHours.isOpenNow("매일 10:00~22:00", "매주 토, 일", at(30, 12))) // 일
        assertEquals(true, OpeningHours.isOpenNow("매일 10:00~22:00", "매주 토, 일", at(28, 12)))  // 금
    }

    @Test fun `법정공휴일 표기는 요일 휴무로 오판하지 않음`() {
        // '법정공휴일'에 '일' 글자가 있어도 일요일 휴무로 처리하면 안 됨
        assertEquals(true, OpeningHours.isOpenNow("매일 10:00~22:00", "법정공휴일", at(30, 12)))
    }

    @Test fun `운영시간 정보 없으면 null`() {
        assertNull(OpeningHours.isOpenNow(null, "연중무휴", at(24, 12)))
        assertNull(OpeningHours.isOpenNow("", null, at(24, 12)))
    }

    @Test fun `연중무휴여도 시간표가 있으면 시간표를 따름`() {
        val ot = "연중무휴 09:00~18:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(24, 10)))
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(24, 3)))   // 새벽엔 종료
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(24, 20)))
    }

    @Test fun `연중 키워드만 있고 시간표 없으면 상시 영업`() {
        assertEquals(true, OpeningHours.isOpenNow("연중무휴", null, at(24, 3)))
        assertEquals(true, OpeningHours.isOpenNow("연중 개방", null, at(24, 3)))
    }

    @Test fun `브레이크타임 구간에는 영업중 아님`() {
        val ot = "매일 11:00~21:00, 브레이크타임 15:00~17:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(24, 13)))
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(24, 16)))  // 브레이크
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(24, 18)))
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(24, 22))) // 마감 후
    }

    @Test fun `휴게시간 표기도 브레이크로 처리`() {
        val ot = "09:00~18:00, 휴게시간 12:00~13:00"
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(24, 12, 30)))
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(24, 14)))
    }

    @Test fun `라스트오더 표기는 영업 판정에 영향 없음`() {
        val ot = "매일 10:00~21:00, 라스트오더 20:00~20:30"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(24, 20, 15))) // LO 중이어도 영업중
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(24, 21, 30)))
    }

    @Test fun `세그먼트 단위 상시 표기 - 주말 24시간`() {
        val ot = "평일 09:00~18:00, 주말 24시간"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(29, 3)))    // 토 새벽
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(24, 3)))   // 월 새벽
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(24, 10)))   // 월 오전
    }

    // ===== weeklySchedule (요일별 표) =====

    @Test fun `요일 표 - 요일범위와 별도 토요일 시간`() {
        val table = OpeningHours.weeklySchedule("월~금 09:00~19:00, 토 09:00~14:00", "매주 일요일")!!
        assertEquals("09:00~19:00", table[0].hours)  // 월
        assertEquals("09:00~19:00", table[4].hours)  // 금
        assertEquals("09:00~14:00", table[5].hours)  // 토
        assertEquals(true, table[6].isClosed)        // 일 = 정기휴무
    }

    @Test fun `요일 표 - 브레이크타임은 별도 필드로`() {
        val table = OpeningHours.weeklySchedule("매일 11:00~21:00, 브레이크타임 15:00~17:00", null)!!
        assertEquals("11:00~21:00", table[2].hours)
        assertEquals(listOf("15:00~17:00"), table[2].breaks)
    }

    @Test fun `요일 표 - 주말 24시간 세그먼트`() {
        val table = OpeningHours.weeklySchedule("평일 09:00~18:00, 주말 24시간", null)!!
        assertEquals("09:00~18:00", table[0].hours)  // 월
        assertEquals("24시간", table[5].hours)        // 토
    }

    @Test fun `요일 표 - 시간 패턴 없으면 null`() {
        assertNull(OpeningHours.weeklySchedule("연중무휴", null))
        assertNull(OpeningHours.weeklySchedule("문의 요망", null))
        assertNull(OpeningHours.weeklySchedule(null, null))
    }

    @Test fun `요일 표 - 24시간 키워드만 있으면 전 요일 24시간`() {
        val table = OpeningHours.weeklySchedule("24시간", null)!!
        assertEquals("24시간", table[0].hours)
        assertEquals("24시간", table[6].hours)
    }

    @Test fun `법정공휴일 구간을 일요일 시간으로 오인하지 않음`() {
        // "공휴일"의 '일' 글자가 요일 추출에서 일요일로 매칭되면 안 된다
        val ot = "토~목 10:00~22:00, 법정공휴일 10:00~19:00"
        val table = OpeningHours.weeklySchedule(ot, "매주 금요일")!!
        assertEquals("10:00~22:00", table[6].hours)  // 일 — 공휴일 구간 제외
        assertEquals(true, table[4].isClosed)        // 금 = 정기휴무
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(30, 20))) // 일 20시 → 영업중
    }

    @Test fun `공휴일이 요일과 병기되면 요일 쪽으로 판정`() {
        val ot = "주말·공휴일 10:00~18:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(29, 12)))  // 토 정오 → 영업중
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(24, 12))) // 월 정오 → 종료
    }

    @Test fun `공휴일 전용 시간표만 있으면 표 대신 원문 폴백`() {
        // 어느 요일에도 배정 불가 → weeklySchedule null (호출부가 원문 표시)
        assertNull(OpeningHours.weeklySchedule("법정공휴일 10:00~19:00", null))
    }

    @Test fun `쉼표 없는 라스트오더 표기도 영업 구간을 잃지 않음`() {
        val ot = "매일 10:00~22:00 라스트오더 21:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(24, 12)))
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(24, 23)))
        assertEquals("10:00~22:00", OpeningHours.weeklySchedule(ot, null)!![0].hours)
    }

    @Test fun `쉼표 없는 브레이크타임 표기 - 영업 구간과 휴게 구간 분리`() {
        val ot = "매일 11:00~21:00 브레이크타임 15:00~17:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(24, 13)))
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(24, 16)))  // 브레이크
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(24, 18)))
        val day = OpeningHours.weeklySchedule(ot, null)!![0]
        assertEquals("11:00~21:00", day.hours)
        assertEquals(listOf("15:00~17:00"), day.breaks)
    }

    @Test fun `시간 없는 요일 세그먼트는 다음 세그먼트의 시간을 상속`() {
        // 실 데이터 표기: "월~수, 금 09:00~20:00" = 월~수와 금 모두 09:00~20:00
        val ot = "월~수, 금 09:00~20:00, 목 09:00~20:30"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(24, 10)))   // 월 → 상속된 09~20
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(24, 21)))  // 월 21시 → 종료
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(27, 20, 15))) // 목 20:15 → 영업중
        val table = OpeningHours.weeklySchedule(ot, null)!!
        assertEquals("09:00~20:00", table[1].hours)   // 화
        assertEquals("09:00~20:30", table[3].hours)   // 목
        assertNull(table[5].hours)                     // 토 — 정보 없음
    }

    @Test fun `요일과 공휴일 나열이 섞인 상속 - 토~일, 법정공휴일`() {
        // "토~일, 법정공휴일 08:30~13:30": 토·일이 뒤 세그먼트의 시간을 상속하고
        // 공휴일 세그먼트 자체는 어느 요일에도 배정되지 않는다
        val ot = "월~금 08:40~18:00, 토~일, 법정공휴일 08:30~13:30"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(29, 10)))   // 토 10시 → 영업중
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(29, 15)))  // 토 15시 → 종료
        val table = OpeningHours.weeklySchedule(ot, null)!!
        assertEquals("08:30~13:30", table[6].hours)   // 일
        assertEquals("08:40~18:00", table[0].hours)   // 월
    }

    // 2024-06: 1일=토. 일요일은 2·9·16·23·30일(30일이 마지막 주), 토요일은 1·8·15·22·29일
    private fun on(month: Int, day: Int, hour: Int = 12) = LocalDateTime.of(2024, month, day, hour, 0)

    @Test fun `자정 넘김 영업은 시작한 요일 기준 - 다음 날 새벽만 영업`() {
        val ot = "금 18:00~02:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(28, 23)))   // 금 23시
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(29, 1)))    // 토 01시 = 금요일 영업의 연장
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(28, 1)))   // 금 01시 = 목요일 밤(영업 없음)
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(29, 3)))
    }

    @Test fun `어젯밤 영업의 연장이면 오늘이 휴무여도 영업중`() {
        assertEquals(true, OpeningHours.isOpenNow("매일 18:00~02:00", "매주 토요일", at(29, 1)))  // 토 01시
        assertEquals(false, OpeningHours.isOpenNow("매일 18:00~02:00", "매주 토요일", at(29, 20))) // 토 20시
        assertEquals(false, OpeningHours.isOpenNow("매일 18:00~02:00", "매주 토요일", at(30, 1)))  // 일 01시 = 토(휴무) 밤
    }

    @Test fun `어제 요일에 휴진 표기가 있으면 어젯밤 영업의 연장으로 보지 않는다`() {
        val ot = "월~토 18:00~02:00, 금 휴진"
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(29, 1)))   // 토 01시 = 금(휴진) 밤
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(28, 1)))    // 금 01시 = 목요일 영업의 연장
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(29, 20)))   // 토 20시
    }

    @Test fun `24시 넘김 표기 25시 26시`() {
        assertEquals(true, OpeningHours.isOpenNow("매일 22:00~25:00", null, at(24, 23)))
        assertEquals(true, OpeningHours.isOpenNow("매일 22:00~25:00", null, at(25, 0, 30)))
        assertEquals(false, OpeningHours.isOpenNow("매일 22:00~25:00", null, at(25, 1, 30)))
        assertEquals(true, OpeningHours.isOpenNow("월~금 11:00~21:00, 토 11:00~26:00", null, at(30, 1))) // 일 01시
    }

    @Test fun `시간 없는 요일 세그먼트 - 변동은 판단불가, 휴진은 휴무`() {
        val ot = "월~금 10:00~19:00, 토 변동"
        assertNull(OpeningHours.isOpenNow(ot, null, at(29, 12)))           // 토
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(30, 12)))  // 일 = 시간표에 없음
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(28, 12)))

        val withClosed = "월~토 10:00~20:00, 금 휴진"
        assertEquals(false, OpeningHours.isOpenNow(withClosed, null, at(28, 12))) // 금
        assertEquals(true, OpeningHours.isOpenNow(withClosed, null, at(27, 12)))  // 목
        assertEquals(true, OpeningHours.weeklySchedule(withClosed, null)!![4].isClosed)
    }

    @Test fun `n째주 휴무는 그 주의 요일만`() {
        val cd = "2, 4째주 일요일"
        assertEquals(false, OpeningHours.isOpenNow("매일 10:00~20:00", cd, on(6, 9)))  // 둘째 일요일
        assertEquals(false, OpeningHours.isOpenNow("매일 10:00~20:00", cd, on(6, 23))) // 넷째 일요일
        assertEquals(true, OpeningHours.isOpenNow("매일 10:00~20:00", cd, on(6, 2)))   // 첫째 일요일
        assertEquals(true, OpeningHours.isOpenNow("매일 10:00~20:00", cd, on(6, 16)))
        // 요일 표에는 매주 휴무만 적는다
        assertEquals(false, OpeningHours.weeklySchedule("매일 10:00~20:00", cd)!![6].isClosed)
    }

    @Test fun `매주 휴무와 n째주 휴무가 섞여도 매주 휴무를 잃지 않는다`() {
        val cd = "매주 화요일, 2, 4째주 일요일"
        assertEquals(false, OpeningHours.isOpenNow("매일 10:00~20:00", cd, on(6, 25))) // 화
        assertEquals(false, OpeningHours.isOpenNow("매일 10:00~20:00", cd, on(6, 9)))
        assertEquals(true, OpeningHours.isOpenNow("매일 10:00~20:00", cd, on(6, 16)))
        assertEquals(true, OpeningHours.weeklySchedule("매일 10:00~20:00", cd)!![1].isClosed)
    }

    @Test fun `서수 표기 변형 - 첫째 셋째, 번째, 날짜 숫자 무시`() {
        val ot = "매일 10:00~20:00"
        assertEquals(false, OpeningHours.isOpenNow(ot, "매주 일요일, 매주 첫째 셋째주 토요일 휴무", on(6, 15))) // 셋째 토
        assertEquals(true, OpeningHours.isOpenNow(ot, "매주 일요일, 매주 첫째 셋째주 토요일 휴무", on(6, 8)))   // 둘째 토
        assertEquals(false, OpeningHours.isOpenNow(ot, "매달 2, 4번째 토요일", on(6, 22)))
        assertEquals(true, OpeningHours.isOpenNow(ot, "매달 2, 4번째 토요일", on(6, 29)))
        assertEquals(false, OpeningHours.isOpenNow(ot, "매월 10일, 4째주 일요일", on(6, 23)))
        assertEquals(true, OpeningHours.isOpenNow(ot, "매월 10일, 4째주 일요일", on(6, 9)))      // 10 은 날짜
    }

    @Test fun `마지막 주 휴무`() {
        val ot = "매일 10:00~20:00"
        val cd = "매주 일요일, 법정공휴일, 매달 마지막 주 토요일"
        assertEquals(false, OpeningHours.isOpenNow(ot, cd, on(6, 29))) // 마지막 토
        assertEquals(true, OpeningHours.isOpenNow(ot, cd, on(6, 22)))
        assertEquals(false, OpeningHours.isOpenNow(ot, cd, on(6, 23))) // 매주 일
    }

    @Test fun `격주와 제외 표기는 휴무로 단정하지 않는다`() {
        val ot = "매일 10:00~20:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, "격주 일요일", on(6, 9)))
        assertEquals(true, OpeningHours.isOpenNow(ot, "격주 일, 월", on(6, 10)))   // 월도 격주
        assertEquals(false, OpeningHours.isOpenNow(ot, "매주 일요일, 격주 토요일", on(6, 9)))
        assertEquals(true, OpeningHours.isOpenNow(ot, "매주 일요일, 격주 토요일", on(6, 8)))
        assertEquals(true, OpeningHours.isOpenNow(ot, "매주 일요일(넷째주 제외), 법정공휴일", on(6, 9)))
    }

    // tools/fetch_pharmacy_hours.py 가 약국 정보 서비스에서 만들어 내는 표기
    @Test fun `약국 정보 서비스 표기 - 요일 구간과 공휴일 구간, 휴무일`() {
        val ot = "월~금 09:00~19:00, 토 09:00~14:00, 법정공휴일 09:00~13:00"
        val closed = "매주 일요일"
        assertEquals(true, OpeningHours.isOpenNow(ot, closed, at(24, 18)))   // 월 18시
        assertEquals(true, OpeningHours.isOpenNow(ot, closed, at(29, 10)))   // 토 10시
        assertEquals(false, OpeningHours.isOpenNow(ot, closed, at(29, 15)))  // 토 15시
        assertEquals(false, OpeningHours.isOpenNow(ot, closed, at(30, 10)))  // 일 — 공휴일 구간을 일요일로 보지 않음
        assertEquals(false, OpeningHours.isOpenNow("월~금 09:00~18:00", "매주 토, 일, 법정공휴일", at(29, 10)))
    }

    @Test fun `약국 정보 서비스 표기 - 24시 넘는 종료 시각`() {
        val ot = "월~목 09:00~20:00, 금~토 09:00~25:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, "매주 일요일, 법정공휴일", at(30, 0, 30)))  // 일 00:30 = 토 영업의 연장
        assertEquals(false, OpeningHours.isOpenNow(ot, "매주 일요일, 법정공휴일", at(30, 2)))
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(27, 21)))                        // 목 21시
    }

    // 2024-06-24(월) ~ 30(일)
    @Test fun `요일과 시간 사이에 쉼표 - 시간은 앞 요일의 것`() {
        val ot = "월~금, 09:30~19:00, 토 09:30~16:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(24, 18)))    // 월 18시
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(29, 15)))    // 토 15시
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(29, 17)))   // 토 17시 — 평일 시간이 토요일에 붙지 않는다
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(30, 10)))   // 일 — 휴무일 표기가 없어도 영업 아님
        val table = OpeningHours.weeklySchedule(ot, null)!!
        assertEquals("09:30~19:00", table[0].hours)
        assertEquals("09:30~16:00", table[5].hours)
        assertEquals(null, table[6].hours)
    }

    @Test fun `요일과 시간 사이에 쉼표 - 뒤 구간도 같은 표기`() {
        val ot = "월~금 07:00~23:00, 토~일, 09:00~23:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(24, 7, 30)))   // 월 07:30
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(29, 7, 30)))  // 토 07:30
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(30, 22)))      // 일 22시
    }

    @Test fun `요일 없는 첫 구간은 여전히 매일`() {
        val ot = "09:00~18:00, 토 09:00~13:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(24, 17)))
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(30, 17)))
    }

    @Test fun `쉼표 없이 이어진 요일 구간`() {
        val ot = "월~금 09:00~19:15 토 09:00~14:15"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(29, 10)))    // 토 10시 — 예전엔 영업종료
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(29, 15)))   // 토 15시
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(24, 18)))    // 월 18시
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(30, 10)))   // 일
        val table = OpeningHours.weeklySchedule(ot, null)!!
        assertEquals("09:00~19:15", table[0].hours)
        assertEquals("09:00~14:15", table[5].hours)
    }

    @Test fun `마침표로 이어진 요일 구간과 세 구간`() {
        assertEquals(true, OpeningHours.isOpenNow("월~금 10:00~19:00. 토 10:00~16:00", null, at(29, 11)))
        assertEquals(false, OpeningHours.isOpenNow("월~금 10:00~19:00. 토 10:00~16:00", null, at(29, 17)))
        val ot = "월~금 08:00~19:00 토 08:00~16:00 일 11:00~18:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(30, 12)))
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(30, 9)))
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(29, 17)))
    }

    @Test fun `쉼표 없이 이어진 공휴일 구간은 요일 시간으로 쓰지 않는다`() {
        val ot = "월~금 09:00~20:30 토 09:00~17:00 법정공휴일 09:00~13:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(24, 20)))    // 월 20시 — 공휴일 13시 마감과 무관
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(29, 16)))    // 토 16시
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(30, 10)))   // 일
        assertEquals("09:00~20:30", OpeningHours.weeklySchedule(ot, null)!![0].hours)
    }

    @Test fun `쉼표 없는 브레이크타임은 요일 경계로 나누지 않는다`() {
        val ot = "매일 11:00~21:00 브레이크타임 15:00~17:00"
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(24, 16)))
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(24, 18)))
    }

    @Test fun `오전에 열어 오전에 닫는 표기는 12시간제 오타로 본다`() {
        val ot = "월~토 10:00~07:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(24, 18)))     // 월 18시
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(24, 20)))    // 월 20시 — 오후 7시 마감
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(25, 3)))     // 화 새벽 3시 — 밤샘 영업이 아니다
        assertEquals(false, OpeningHours.isOpenNow("월~금 09:00~07:30, 토 09:00~16:00", null, at(29, 5)))
    }

    @Test fun `오후에 여는 자정 넘김은 그대로 밤샘 영업`() {
        assertEquals(true, OpeningHours.isOpenNow("매일 15:00~11:00", null, at(25, 3)))    // 숙박
        assertEquals(true, OpeningHours.isOpenNow("매일 18:00~02:00", null, at(25, 1)))
        assertEquals(true, OpeningHours.isOpenNow("매일 09:00~02:00", null, at(25, 1)))    // 새벽 4시 전 마감은 밤샘
        assertEquals(true, OpeningHours.isOpenNow("매일 00:00~00:00", null, at(25, 3)))    // 종일
    }

    @Test fun `요일표는 12시간제 오타를 읽은 시각으로 적는다`() {
        val table = OpeningHours.weeklySchedule("월~금 09:00~07:30, 토 9:00 - 4:00", "매주 일요일")!!
        assertEquals("09:00~19:30", table[0].hours)
        assertEquals("9:00 - 16:00", table[5].hours)   // 여는 시각·구분자는 원문 그대로
        assertEquals(null, table[6].hours)
    }

    @Test fun `요일표는 오타가 아닌 시간을 원문 그대로 적는다`() {
        assertEquals("15:00~11:00", OpeningHours.weeklySchedule("매일 15:00~11:00", null)!![0].hours)   // 숙박
        assertEquals("18:00~25:00", OpeningHours.weeklySchedule("매일 18:00~25:00", null)!![0].hours)
        assertEquals("9:00~18:00", OpeningHours.weeklySchedule("매일 9:00~18:00", null)!![0].hours)
        val withBreak = OpeningHours.weeklySchedule("매일 11:00~21:00 브레이크타임 15:00~17:00", null)!![0]
        assertEquals("11:00~21:00" to listOf("15:00~17:00"), withBreak.hours to withBreak.breaks)
    }

    @Test fun `원문 표기는 오타 구간만 고친다`() {
        assertEquals("월~토 10:00~19:00 (점심 12:30~13:30)", OpeningHours.displayText("월~토 10:00~07:00 (점심 12:30~13:30)"))
        assertEquals("예약제 운영, 문의 후 방문", OpeningHours.displayText("예약제 운영, 문의 후 방문"))
        assertEquals("매일 18:00~02:00", OpeningHours.displayText("매일 18:00~02:00"))
    }

    // ── 휴무일 요일 범위 ──

    @Test fun `휴무일 요일 범위 - 매주 토~일`() {
        val ot = "매일 09:00~18:00"
        assertEquals(false, OpeningHours.isOpenNow(ot, "매주 토~일", at(29, 10)))  // 토
        assertEquals(false, OpeningHours.isOpenNow(ot, "매주 토~일", at(30, 10)))  // 일
        assertEquals(true, OpeningHours.isOpenNow(ot, "매주 토~일", at(28, 10)))   // 금
        val table = OpeningHours.weeklySchedule(ot, "매주 토~일")!!
        assertEquals(listOf(false, false, false, false, false, true, true), table.map { it.isClosed })
    }

    @Test fun `휴무일 요일 범위 - 주를 넘기는 범위와 나열 혼합, 요일 접미사`() {
        val ot = "매일 09:00~18:00"
        // 토~월 = 토, 일, 월
        val wrap = "1월1일, 설, 추석 당일, 매주 토~월"
        assertEquals(false, OpeningHours.isOpenNow(ot, wrap, at(24, 10)))  // 월
        assertEquals(true, OpeningHours.isOpenNow(ot, wrap, at(25, 10)))   // 화
        assertEquals(false, OpeningHours.isOpenNow(ot, wrap, at(30, 10)))  // 일
        // 월~수, 금
        assertEquals(false, OpeningHours.isOpenNow(ot, "매주 월~수, 금", at(26, 10)))  // 수
        assertEquals(true, OpeningHours.isOpenNow(ot, "매주 월~수, 금", at(27, 10)))   // 목
        assertEquals(false, OpeningHours.isOpenNow(ot, "매주 월~수, 금", at(28, 10)))  // 금
        assertEquals(false, OpeningHours.isOpenNow(ot, "토요일~일요일", at(29, 10)))
        assertEquals(true, OpeningHours.isOpenNow(ot, "토요일~일요일", at(28, 10)))
    }

    @Test fun `휴무일 요일 범위 - 격주면 단정하지 않고, 달 범위는 요일로 읽지 않는다`() {
        val ot = "매일 09:00~18:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, "격주 토~일", at(29, 10)))
        assertEquals(true, OpeningHours.isOpenNow(ot, "12월~2월 휴장", at(24, 10)))  // 월요일 — '월~'을 요일로 읽으면 휴무가 된다
    }

    // ── 계절별 운영시간 ──

    /** 2024-01-08=월, 09=화 */
    private fun winter(day: Int, hour: Int, min: Int = 0) = LocalDateTime.of(2024, 1, day, hour, min)

    @Test fun `달이 적힌 계절 구간은 그 달에만 적용`() {
        val ot = "화~일 3~10월 09:00~18:00, 11~2월 09:00~17:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(25, 17, 30)))       // 6월 화 17:30 → 여름 시간
        assertEquals(false, OpeningHours.isOpenNow(ot, null, winter(9, 17, 30)))   // 1월 화 17:30 → 겨울엔 17시 마감
        assertEquals(true, OpeningHours.isOpenNow(ot, null, winter(9, 16, 30)))
    }

    @Test fun `요일 없는 계절 구간은 앞 구간의 요일을 따른다 - 쉬는 월요일`() {
        val ot = "화~일 3~10월 09:00~18:00, 11~2월 09:00~17:00"
        assertEquals(false, OpeningHours.isOpenNow(ot, null, winter(8, 12)))  // 1월 월요일
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(24, 12)))     // 6월 월요일
    }

    @Test fun `달 표기 변형 - 월이 양쪽에 붙거나 해를 넘기는 범위, 쉼표 없는 나열`() {
        assertEquals(false, OpeningHours.isOpenNow("매일 3월~10월 09:00~18:00, 11월~2월 08:30~17:30", null, winter(9, 17, 45)))
        assertEquals(true, OpeningHours.isOpenNow("매일 3월~10월 09:00~18:00, 11월~2월 08:30~17:30", null, winter(9, 8, 45)))
        val runOn = "매일 11~3월 08:30~18:00 4~10월 08:30~18:30"
        assertEquals(false, OpeningHours.isOpenNow(runOn, null, winter(9, 18, 15)))
        assertEquals(true, OpeningHours.isOpenNow(runOn, null, at(25, 18, 15)))
    }

    @Test fun `기본 시간에 특정 달만 다른 구간이 붙으면 그 달엔 그 구간만`() {
        val longer = "매일 09:00~18:00, 7~9월 09:00~19:00"
        assertEquals(false, OpeningHours.isOpenNow(longer, null, at(25, 18, 30)))                            // 6월
        assertEquals(true, OpeningHours.isOpenNow(longer, null, LocalDateTime.of(2024, 7, 2, 18, 30)))       // 7월
        val shorter = "매일 10:00~21:30 ,동절기12월~2월 10:00~21:00"
        assertEquals(true, OpeningHours.isOpenNow(shorter, null, at(25, 21, 15)))
        assertEquals(false, OpeningHours.isOpenNow(shorter, null, winter(9, 21, 15)))
    }

    @Test fun `쉼표로 갈린 달 나열은 한 계절`() {
        val ot = "매일 2~4월, 10월 09:00~18:00, 5~9월 08:30~18:30"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, LocalDateTime.of(2024, 10, 1, 17, 0)))
        assertEquals(true, OpeningHours.isOpenNow(ot, null, LocalDateTime.of(2024, 3, 5, 17, 0)))
        assertEquals(false, OpeningHours.isOpenNow(ot, null, LocalDateTime.of(2024, 3, 5, 18, 15)))
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(25, 18, 15)))
    }

    @Test fun `쉼표로 떨어진 달 숫자와 계절 조각은 뒤 구간에 붙는다`() {
        val list = "매일 2~4월, 10월 09:00~18:00, 5~9월 08:30~18:30, 1, 11, 12월 09:00~17:30"
        assertEquals(true, OpeningHours.isOpenNow(list, null, winter(9, 17, 15)))    // 1월
        assertEquals(false, OpeningHours.isOpenNow(list, null, winter(9, 17, 45)))
        assertEquals(true, OpeningHours.isOpenNow(list, null, LocalDateTime.of(2024, 11, 5, 17, 15)))
        val fiveNine = "매일 10~4월 10:00~18:00, 5, 9월 10:00~19:00, 6~8월 10:00~20:00"
        assertEquals(true, OpeningHours.isOpenNow(fiveNine, null, LocalDateTime.of(2024, 5, 7, 18, 30)))
        assertEquals(false, OpeningHours.isOpenNow(fiveNine, null, LocalDateTime.of(2024, 5, 7, 19, 30)))
        assertEquals(true, OpeningHours.isOpenNow(fiveNine, null, at(25, 19, 30)))   // 6월
        val split = "화~일 4월~9월 10:00~18:00, 10월~03월, 화~일 10:00~17:00"
        assertEquals(false, OpeningHours.isOpenNow(split, null, winter(9, 17, 30)))
        assertEquals(true, OpeningHours.isOpenNow(split, null, winter(9, 16, 30)))
        assertEquals(true, OpeningHours.isOpenNow(split, null, at(25, 17, 30)))
        assertEquals(false, OpeningHours.isOpenNow(split, null, winter(8, 12)))      // 월
    }

    @Test fun `달을 모르는 계절 표기 - 두 계절의 판정이 같을 때만 답한다`() {
        val ot = "화~일 하절기 09:00~18:00, 동절기 09:00~17:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(25, 12)))        // 어느 계절이든 영업
        assertEquals(null, OpeningHours.isOpenNow(ot, null, at(25, 17, 30)))    // 계절에 따라 갈림
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(25, 19)))       // 어느 계절이든 종료
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(24, 12)))       // 월요일은 어느 계절이든 쉼
    }

    @Test fun `달을 모르는 계절 표기 - 쉼표 없이 이어지거나 한 계절만 적힌 경우`() {
        val runOn = "화~일 하절기 10:00~19:00 동절기 10:00~18:00"
        assertEquals(null, OpeningHours.isOpenNow(runOn, null, at(25, 18, 30)))
        assertEquals(true, OpeningHours.isOpenNow(runOn, null, at(25, 17)))
        assertEquals(false, OpeningHours.isOpenNow(runOn, null, at(24, 17)))    // 월
        val override = "화~일 09:00~18:00, 동절기 09:00~17:00"
        assertEquals(null, OpeningHours.isOpenNow(override, null, at(25, 17, 30)))
        assertEquals(true, OpeningHours.isOpenNow(override, null, at(25, 16)))
        assertEquals(false, OpeningHours.isOpenNow(override, null, at(24, 16)))  // 월
    }

    @Test fun `계절마다 요일이 다르면 요일도 계절별로 본다`() {
        val ot = "하절기 수~월 09:00~18:00, 동절기 수~일 10:00~17:00"
        assertEquals(null, OpeningHours.isOpenNow(ot, null, at(24, 12)))    // 월: 하절기엔 영업, 동절기엔 쉼
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(25, 12)))   // 화: 둘 다 쉼
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(26, 12)))    // 수
    }

    @Test fun `성수기 표기의 수를 수요일로 읽지 않는다`() {
        val ot = "매일 09:00~18:00, 성수기 09:00~19:30"
        assertEquals(null, OpeningHours.isOpenNow(ot, null, at(24, 19)))    // 월 19시: 성수기면 영업
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(24, 12)))
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(26, 20)))   // 수
    }

    @Test fun `계절별 시간표는 요일 표 대신 원문으로`() {
        assertNull(OpeningHours.weeklySchedule("화~일 3~10월 09:00~18:00, 11~2월 09:00~17:00", "매주 월요일"))
        assertNull(OpeningHours.weeklySchedule("매일 하절기 09:00~18:00, 동절기 09:00~17:00", null))
    }

    @Test fun `시각에 붙은 월은 달로 읽지 않는다`() {
        // 원본 오타: "18:10월" — 10월로 읽으면 화~목이 10월에만 영업하는 것이 된다
        val ot = "화, 수, 목 08:30~18:10월, 금 08:30~19:00, 토 08:30~17:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(27, 12)))   // 6월 목
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(28, 18, 30)))
    }

    @Test fun `괄호로 덧붙인 요일의 닫는 시각 - 같은 시각에 열어 그 시각에 닫는다`() {
        val ot = "월~금 09:00~19:00(토 17:00)"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(29, 11)))    // 토 11시
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(29, 18)))   // 토 18시
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(28, 18)))    // 금 18시는 그대로
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(30, 11)))   // 일
        assertEquals("09:00~17:00", OpeningHours.weeklySchedule(ot, null)!![5].hours)

        val fri = "월~목, 토 09:00~19:00(금 21:00)"
        assertEquals(true, OpeningHours.isOpenNow(fri, null, at(28, 20)))   // 금 20시
        assertEquals(false, OpeningHours.isOpenNow(fri, null, at(27, 20)))  // 목 20시
        assertEquals(true, OpeningHours.isOpenNow(fri, null, at(29, 10)))   // 토
    }

    @Test fun `끝에 붙은 쉼표·겹친 쉼표는 구간이 아니다 - 쉬는 날은 정보 없음이 아니라 종료`() {
        val ot = "월~금 09:00~18:00, 토 09:00~13:00,"
        assertEquals(false, OpeningHours.isOpenNow(ot, null, at(30, 11)))   // 일
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(29, 11)))    // 토
        assertNull(OpeningHours.weeklySchedule(ot, null)!![6].hours)

        val doubled = "토 09:00~15:00,, 월 09:00~19:00,"
        assertEquals(false, OpeningHours.isOpenNow(doubled, null, at(30, 11)))
        assertEquals(true, OpeningHours.isOpenNow(doubled, null, at(24, 11)))
    }

    @Test fun `낱말 속 요일 글자는 요일이 아니다 - 일반진료는 매일`() {
        val ot = "일반진료 10:00~20:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(24, 11)))    // 월
        assertEquals(true, OpeningHours.isOpenNow(ot, null, at(30, 11)))    // 일
        // 붙여 쓴 요일·"요일" 접미는 그대로 요일이다
        assertEquals(false, OpeningHours.isOpenNow("월수금 10:00~20:00", null, at(25, 11)))   // 화
        assertEquals(true, OpeningHours.isOpenNow("월수금 10:00~20:00", null, at(26, 11)))    // 수
        assertEquals(true, OpeningHours.isOpenNow("토요일 10:00~20:00", null, at(29, 11)))
        assertEquals(false, OpeningHours.isOpenNow("토요일 10:00~20:00", null, at(30, 11)))
    }

    // --- 양력 고정 공휴일 (2024-08-15 광복절=목, 2024-12-25 성탄절=수, 2025-01-01 신정=수) ---

    private fun on(year: Int, month: Int, day: Int, hour: Int) = LocalDateTime.of(year, month, day, hour, 0)

    @Test fun `양력 고정 공휴일만 공휴일로 안다`() {
        listOf(1 to 1, 3 to 1, 5 to 5, 6 to 6, 8 to 15, 10 to 3, 10 to 9, 12 to 25).forEach { (m, d) ->
            assertEquals("$m/$d", true, OpeningHours.isFixedHoliday(java.time.LocalDate.of(2027, m, d)))
        }
        assertEquals(false, OpeningHours.isFixedHoliday(java.time.LocalDate.of(2027, 8, 16)))
        assertEquals(false, OpeningHours.isFixedHoliday(java.time.LocalDate.of(2027, 2, 7))) // 설(음력)은 모른다
    }

    @Test fun `휴무일에 법정공휴일이 있으면 평일 공휴일에 쉰다`() {
        val ot = "월~금 09:00~18:00"
        assertEquals(false, OpeningHours.isOpenNow(ot, "매주 일요일, 법정공휴일", on(2024, 8, 15, 11)))
        assertEquals(true, OpeningHours.isOpenNow(ot, "매주 일요일, 법정공휴일", on(2024, 8, 16, 11)))  // 다음 날 금요일
        assertEquals(true, OpeningHours.isOpenNow(ot, "매주 일요일", on(2024, 8, 15, 11)))              // 공휴일 언급 없음
        assertEquals(true, OpeningHours.isOpenNow(ot, "연중무휴", on(2024, 8, 15, 11)))
        // 시간표가 없어도 공휴일 휴무는 안다
        assertEquals(false, OpeningHours.isOpenNow(null, "법정공휴일", on(2024, 8, 15, 11)))
        assertEquals(false, OpeningHours.isOpenNow("24시간", "법정공휴일", on(2024, 8, 15, 11)))
    }

    @Test fun `법정공휴일 다음날 휴무는 공휴일 당일 휴무가 아니다`() {
        assertEquals(true, OpeningHours.isOpenNow("매일 09:00~18:00", "매주 월요일, 법정공휴일 다음날", on(2024, 8, 15, 11)))
    }

    @Test fun `1월 1일 휴무 표기는 신정에만 쉰다`() {
        val ot = "매일 09:00~18:00"
        assertEquals(false, OpeningHours.isOpenNow(ot, "1월1일, 설, 추석 당일, 매주 월요일", on(2025, 1, 1, 11)))
        assertEquals(true, OpeningHours.isOpenNow(ot, "1월1일, 설, 추석 당일, 매주 월요일", on(2024, 12, 25, 11)))
        assertEquals(true, OpeningHours.isOpenNow(ot, "11월1일", on(2025, 1, 1, 11)))
    }

    @Test fun `공휴일 시간을 따로 적은 곳은 공휴일에 그 시간으로 판정한다`() {
        val ot = "월~금 09:00~21:00, 토 09:00~18:00, 법정공휴일 10:00~14:00"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, on(2024, 8, 15, 11)))
        assertEquals(false, OpeningHours.isOpenNow(ot, null, on(2024, 8, 15, 16)))   // 평일이면 열었을 시각
        assertEquals(false, OpeningHours.isOpenNow(ot, null, on(2024, 8, 15, 9)))
        assertEquals(true, OpeningHours.isOpenNow(ot, null, on(2024, 8, 16, 16)))    // 평일은 그대로
        // 휴무일에 법정공휴일이 적혀 있어도 공휴일 시간이 있으면 그 시간을 따른다
        assertEquals(true, OpeningHours.isOpenNow(ot, "매주 일요일, 법정공휴일", on(2024, 8, 15, 11)))
    }

    @Test fun `요일과 함께 적힌 공휴일 시간 - 토~일, 법정공휴일`() {
        val ot = "월~금 09:00~19:00, 토~일, 법정공휴일 08:30~13:30"
        assertEquals(true, OpeningHours.isOpenNow(ot, null, on(2024, 8, 15, 9)))
        assertEquals(false, OpeningHours.isOpenNow(ot, null, on(2024, 8, 15, 15)))
        assertEquals(true, OpeningHours.isOpenNow(ot, null, on(2024, 8, 16, 15)))
    }

    @Test fun `공휴일 전날 밤 영업의 새벽 연장은 그대로 영업중`() {
        // 8/14(수) 18:00~02:00 → 8/15 01시는 어젯밤 영업의 연장
        assertEquals(true, OpeningHours.isOpenNow("매일 18:00~02:00", "법정공휴일", on(2024, 8, 15, 1)))
        assertEquals(false, OpeningHours.isOpenNow("매일 18:00~02:00", "법정공휴일", on(2024, 8, 15, 20)))
        // 공휴일 밤에 쉬었으면 다음 날 새벽 연장도 없다
        assertEquals(false, OpeningHours.isOpenNow("매일 18:00~02:00", "법정공휴일", on(2024, 8, 16, 1)))
    }

    @Test fun `음력 공휴일은 알 수 없어 평소 요일대로 판정한다`() {
        // 2024-09-17 추석(화)
        assertEquals(true, OpeningHours.isOpenNow("월~금 09:00~18:00", "매주 일요일, 법정공휴일", on(2024, 9, 17, 11)))
    }
}
