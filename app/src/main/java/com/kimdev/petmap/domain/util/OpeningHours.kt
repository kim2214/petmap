package com.kimdev.petmap.domain.util

import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 운영시간/휴무일 문자열을 해석해 현재 영업 여부를 판단한다(베스트에포트).
 *
 * 지원 형식 예:
 *  - "매일 10:00~22:00", "10:00 - 21:00"
 *  - "월~금 09:00~18:00, 토 09:00~14:00"  (요일범위 + 복수 구간)
 *  - "월~수, 금 09:00~20:00"  (시간 없는 요일 세그먼트는 다음 세그먼트의 시간을 상속)
 *  - "월~금, 09:30~19:00, 토 09:30~16:00"  (요일과 시간 사이에 쉼표 — 시간은 앞 요일의 것)
 *  - "월~금 09:00~19:00 토 09:00~14:00", "월~금 10:00~19:00. 토 10:00~16:00"  (쉼표 없이 이어진 요일)
 *  - "월~토 10:00~07:00"  (오전에 열어 오전에 닫는 표기는 오후 7시를 12시간제로 적은 것으로 본다)
 *  - "토~일, 법정공휴일 08:30~13:30"  (공휴일 표기는 요일로 배정하지 않음)
 *  - "매일 15:00~11:00", "18:00~25:00"  (자정 넘김 — 넘긴 부분은 시작한 요일의 영업으로 본다)
 *  - "월~금 10:00~19:00, 토 변동"  (시간 없는 요일 세그먼트는 그 요일 판단불가, "금 휴진"이면 휴무)
 *  - "매일 00:00~24:00", "24시간", "상시 개방", "연중무휴"
 *  - "연중무휴 09:00~18:00"  (무휴 키워드가 있어도 시간표가 있으면 시간표를 따름)
 *  - "매일 11:00~21:00 브레이크타임 15:00~17:00"  (쉼표 유무와 무관, 키워드 뒤 구간은 휴게)
 *  - "화~일 3~10월 09:00~18:00, 11~2월 09:00~17:00"  (달이 적힌 구간은 그 달에만)
 *  - "매일 하절기 09:00~18:00, 동절기 09:00~17:00"  (어느 달인지 모르는 계절 표기 — 두 계절의 판정이 갈리는 시각은 판단불가)
 * 휴무일 예: "매주 일요일", "매주 토, 일", "매주 토~일", "연중무휴", "법정공휴일",
 *  "2, 4째주 일요일"·"첫째 셋째주 토요일"·"매달 마지막 주 토요일"(날짜로 판정), "격주 일요일"(판단 안 함)
 *
 * 공휴일: 날짜가 고정된 양력 공휴일([isFixedHoliday])에는 휴무일의 "법정공휴일"을 휴무로, 운영시간의
 * "법정공휴일 09:00~13:00" 구간을 그날의 시간으로 읽는다. 설·추석·부처님오신날(음력)과 대체공휴일·선거일은
 * 날짜 목록이 없어 평소 요일대로 판정한다.
 */
object OpeningHours {
    private const val WD = "월화수목금토일" // index 0..6 = 월(Mon)..일(Sun)

    private val TIME = Regex("""(\d{1,2}):(\d{2})\s*[~\-]\s*(\d{1,2}):(\d{2})""")
    private val DAY_RANGE = Regex("""([월화수목금토일])\s*~\s*([월화수목금토일])""")

    // "연중무휴"는 휴무 없음의 신호이지 24시간 영업의 신호가 아니므로 시간표가 없을 때만 상시 영업으로 본다.
    private val ALWAYS_OPEN = listOf("24시간", "상시", "연중")

    // 요일 표에 "24시간"으로 적어도 되는 키워드. "연중(무휴)"은 휴무 없음의 신호일 뿐
    // 24시간 영업이 아니므로 제외한다.
    private val ALWAYS_OPEN_TABLE = listOf("24시간", "상시")

    /** 요일 표에서 상시 영업 세그먼트를 나타내는 표기 */
    const val ALWAYS_OPEN_LABEL = "24시간"

    // 키워드 뒤의 시간 구간은 영업이 아니라 휴게(그 시간엔 이용 불가)
    private val BREAK_KEYWORDS = listOf("브레이크", "휴게", "준비")

    // 정보성 표기 — 뒤의 시간은 영업 구간도 휴게 구간도 아니므로 무시
    private val INFO_KEYWORDS = listOf("라스트오더", "주문마감", "입장마감")

    // 시간 없는 요일 세그먼트가 이 표기를 담으면 그 요일은 휴무("월~토 10:00~20:00, 금 휴진")
    private val CLOSED_KEYWORDS = listOf("휴무", "휴진", "휴관", "휴업", "정기휴일")

    private const val DAY_MINUTES = 24 * 60

    private const val HOLIDAY = "공휴일"

    // 해마다 같은 날인 양력 공휴일 (월, 일): 신정·삼일절·어린이날·현충일·광복절·개천절·한글날·성탄절
    private val FIXED_HOLIDAYS = setOf(1 to 1, 3 to 1, 5 to 5, 6 to 6, 8 to 15, 10 to 3, 10 to 9, 12 to 25)

    /** 날짜가 고정된 양력 공휴일인가. 음력 공휴일·대체공휴일·선거일은 알 수 없어 false. */
    fun isFixedHoliday(date: LocalDate): Boolean = (date.monthValue to date.dayOfMonth) in FIXED_HOLIDAYS

    // "법정공휴일 다음날" 은 공휴일 당일 휴무가 아니다
    private val HOLIDAY_NEXT_DAY = Regex("""공휴일\s*(?:다음\s*날|익일)""")
    private val NEW_YEARS_DAY = Regex("""(?<!\d)1\s*월\s*1\s*일|신정""")

    /** 휴무일 원문이 공휴일([date])에 쉰다고 적었는가 — "법정공휴일", 1월 1일이면 "1월1일"·"신정" 도 */
    private fun closedOnHoliday(closedDays: String?, date: LocalDate): Boolean {
        if (closedDays.isNullOrBlank() || closedDays.contains("무휴")) return false
        if (closedDays.replace(HOLIDAY_NEXT_DAY, "").contains(HOLIDAY)) return true
        return date.monthValue == 1 && date.dayOfMonth == 1 && NEW_YEARS_DAY.containsMatchIn(closedDays)
    }

    // 요일 표기 한 덩어리: "월", "토~일", "월·수", "화요일", "매일", "법정공휴일"
    private const val DAY_TOKEN =
        """(?:[월화수목금토일](?:요일)?(?:\s*[~\-·/]\s*[월화수목금토일](?:요일)?)*|매일|평일|주말|(?:법정)?\s*공휴일)"""

    // 쉼표 없이 이어진 요일 구간의 경계: 시간 범위 뒤에 (요일 표기 + 시간/휴무/변동)이 바로 이어지는 자리.
    // "월~금 09:00~19:15 토 09:00~14:15", "월~금 10:00~19:00. 토 10:00~16:00", "… 토 09:00~17:00 법정공휴일 09:00~13:00"
    private val RUN_ON_BOUNDARY = Regex(
        """(?<=\d:\d{2})[\s.;/·]+(?=""" + DAY_TOKEN + """\s*(?:\d{1,2}:\d{2}|휴무|휴진|휴관|휴업|정기휴일|변동))"""
    )

    // 닫는 시각만 괄호로 덧붙인 요일: "월~금 09:00~19:00(토 17:00)" = 토요일은 같은 시각에 열어 17:00 에 닫는다.
    // 그대로 두면 "토 17:00" 이 시간 범위가 아니라 버려져 토요일이 쉬는 날이 된다 → "…, 토 09:00~17:00" 으로 풀어 읽는다.
    private val PAREN_DAY_CLOSE = Regex(
        """(\d{1,2}:\d{2})(\s*[~\-]\s*\d{1,2}:\d{2})\s*\(\s*(""" + DAY_TOKEN + """)\s*(\d{1,2}:\d{2})\s*\)"""
    )

    // 쉼표 없이 이어진 계절 구간의 경계: "하절기 09:30~20:00 동절기 09:30~19:00", "11~3월 08:30~18:00 4~10월 08:30~18:30"
    private val SEASON_BOUNDARY = Regex(
        """(?<=\d:\d{2})\s+(?=(?:하절기|동절기|하계|동계|여름|겨울|성수기|비수기|\d{1,2}\s*월?\s*~\s*\d{1,2}\s*월))"""
    )

    // 12시간제 오타 판정 기준: 정오 이전에 열고, 여는 시각보다 이른 오전 4시 이후에 닫는 구간
    private const val NOON = 12 * 60
    private const val EARLIEST_MISTYPED_CLOSE = 4 * 60

    /**
     * 요일 하루치 표. [hours] 는 영업 구간 표기("09:00~18:00" 또는 "24시간"),
     * [breaks] 는 브레이크/휴게 구간, [isClosed] 는 정기휴무 여부.
     * hours 가 null 이고 휴무도 아니면 해당 요일 정보를 알 수 없다는 뜻.
     */
    data class DayHours(
        val day: Int, // 0=월 .. 6=일
        val hours: String?,
        val breaks: List<String> = emptyList(),
        val isClosed: Boolean = false,
    )

    // 달을 적지 않은 계절 표기. "성수기"·"비수기"의 '수'가 수요일로 읽히지 않게 요일 판정 전에 걷어낸다.
    private val SEASON_KEYWORDS = listOf("하절기", "동절기", "하계", "동계", "여름", "겨울", "성수기", "비수기")

    // "3~10월", "3월~11월", "7월" — 시각("18:10")이나 두 자리 넘는 숫자에 붙은 것은 달이 아니다
    private val MONTH_RANGE = Regex("""(?<![\d:])(\d{1,2})\s*월?\s*~\s*(\d{1,2})\s*월""")
    private val MONTH_SINGLE = Regex("""(?<![\d:])(\d{1,2})\s*월""")
    private val BARE_NUMBER = Regex("""\s*(\d{1,2})\s*""")
    private val DAY_OF_MONTH = Regex("""\d\s*일""")

    /**
     * 구간이 적용되는 계절. [months] 가 있으면 그 달(1~12)에만, null 이면 어느 달인지 알 수 없는 표기
     * ("하절기", "4월 21일~10월 20일")라 [label] 로만 구분한다.
     */
    private data class Season(val months: Set<Int>?, val label: String)

    private fun seasonOf(seg: String): Season? {
        val singles = MONTH_SINGLE.findAll(seg).map { it.groupValues[1].toInt() }.toList()
        // 날짜 단위 기간("4월 21일~10월 20일")은 달만으로 나눌 수 없다
        if (singles.isNotEmpty() && DAY_OF_MONTH.containsMatchIn(seg)) return Season(null, seg.trim())
        val months = singles.toMutableSet()
        for (m in MONTH_RANGE.findAll(seg)) {
            val from = m.groupValues[1].toInt()
            val to = m.groupValues[2].toInt()
            months += if (from <= to) (from..to) else (from..12) + (1..to)
        }
        if (months.isNotEmpty()) {
            return if (months.all { it in 1..12 }) Season(months, "") else Season(null, seg.trim())
        }
        return SEASON_KEYWORDS.firstOrNull { seg.contains(it) }?.let { Season(null, it) }
    }

    /** 요일 판정에 쓸 텍스트 — 계절 표기와 달("3~10월"의 '월')을 걷어낸 원문 */
    private fun dayTextOf(seg: String): String =
        SEASON_KEYWORDS.fold(seg.replace(MONTH_SINGLE, "")) { s, k -> s.replace(k, "") }

    /**
     * 세그먼트(쉼표 분리 단위) 하나의 파싱 결과.
     * 영업 구간은 첫 브레이크/정보성 키워드 "앞"에서만, 휴게 구간은 브레이크 키워드 "뒤"에서만
     * 추출한다 — 쉼표 없이 한 세그먼트에 섞여 있어도("매일 11:00~21:00 브레이크타임 15:00~17:00")
     * 영업 구간이 통째로 버려지거나 휴게로 오인되지 않는다.
     */
    private data class Segment(
        val raw: String,
        /** 요일 판정용 텍스트. 요일 없는 계절 구간("…, 11~2월 09:00~17:00")은 앞 구간의 것을 물려받는다 */
        val days: String,
        val season: Season?,
        val openRanges: List<Pair<Int, Int>>,
        val openTexts: List<String>,
        val breakRanges: List<Pair<Int, Int>>,
        val breakTexts: List<String>,
        val alwaysOpen: Boolean,
    ) {
        /** 영업 시간도 상시 표기도 없다 — "토 변동"처럼 그 요일 영업 여부를 알 수 없거나, [isClosedMarker] */
        val isTimeless: Boolean get() = openRanges.isEmpty() && !alwaysOpen

        /** "금 휴진" — 시간 없이 휴무만 적은 세그먼트 */
        val isClosedMarker: Boolean get() = isTimeless && CLOSED_KEYWORDS.any { raw.contains(it) }
    }

    private fun MatchResult.toMinutes(): Pair<Int, Int> {
        val open = groupValues[1].toInt() * 60 + groupValues[2].toInt()
        val close = groupValues[3].toInt() * 60 + groupValues[4].toInt()
        // "10:00~07:00"(미용실·병원·용품점에 흔하다)은 밤샘 영업이 아니라 오후 7시를 12시간제로 적은 것이다.
        // 그대로 읽으면 새벽 내내 영업중이 된다. 오후에 여는 "15:00~11:00"(숙박)·"18:00~02:00" 은 해당 없다.
        val mistyped = open <= NOON && close < open && close >= EARLIEST_MISTYPED_CLOSE
        return open to if (mistyped) close + NOON else close
    }

    /**
     * 화면에 보일 시간 구간 표기. 12시간제 오타로 읽은 구간은 읽은 대로("10:00~07:00" → "10:00~19:00") 고쳐 적는다 —
     * 원문대로 두면 배지는 "영업 종료"인데 표에는 새벽까지 여는 것처럼 보인다. 그 밖의 구간은 원문 그대로.
     */
    private fun MatchResult.displayText(): String {
        val close = toMinutes().second
        if (close == groupValues[3].toInt() * 60 + groupValues[4].toInt()) return value
        val closeStart = groups[3]!!.range.first - range.first
        return value.substring(0, closeStart) + "%02d:%02d".format(close / 60, close % 60)
    }

    /**
     * 운영시간 원문을 그대로 보여 줄 때(요일 표로 못 나눈 자유 서식·미리보기·공유) 쓰는 표기.
     * 12시간제 오타 구간만 [isOpenNow] 가 읽는 시각으로 고치고 나머지는 건드리지 않는다.
     */
    fun displayText(operatingTime: String): String = TIME.replace(operatingTime) { it.displayText() }

    /** 세그먼트에서 첫 브레이크/정보성 키워드 앞까지 = 영업 시간대 파트 */
    private fun operatingPart(seg: String): String {
        val cut = (BREAK_KEYWORDS + INFO_KEYWORDS)
            .mapNotNull { k -> seg.indexOf(k).takeIf { it >= 0 } }
            .minOrNull() ?: return seg
        return seg.substring(0, cut)
    }

    /** 브레이크/휴게 키워드 각각의 바로 뒤에 오는 첫 시간 범위 */
    private fun breakMatches(seg: String): List<MatchResult> =
        BREAK_KEYWORDS.mapNotNull { k ->
            val idx = seg.indexOf(k)
            if (idx < 0) null else TIME.find(seg, idx)
        }

    private fun parseSegments(operatingTime: String): List<Segment> {
        val expanded = PAREN_DAY_CLOSE.replace(operatingTime) { m ->
            val (open, rest, day, close) = m.destructured
            "$open$rest, $day $open~$close"
        }
        val pieces = expanded.split(",").flatMap { it.split(RUN_ON_BOUNDARY) }.flatMap { it.split(SEASON_BOUNDARY) }
            // 끝에 붙은 쉼표·겹친 쉼표가 만든 빈 조각 — 두면 "요일 표기 없음 = 매일" 인 시간 없는 구간이 되어
            // 쉬는 날이 "영업 종료"가 아니라 "정보 없음"으로 나온다
            .filter { it.isNotBlank() }
        val segs = pieces.map { seg ->
            val open = operatingPart(seg)
            val openMatches = TIME.findAll(open).toList()
            val breaks = breakMatches(seg)
            Segment(
                raw = seg,
                days = dayTextOf(seg),
                season = seasonOf(seg),
                openRanges = openMatches.map { it.toMinutes() },
                openTexts = openMatches.map { it.displayText() },
                breakRanges = breaks.map { it.toMinutes() },
                breakTexts = breaks.map { it.displayText() },
                alwaysOpen = openMatches.isEmpty() && ALWAYS_OPEN_TABLE.any { open.contains(it) },
            )
        }.toMutableList()
        // "월~수, 금 09:00~20:00" / "토~일, 법정공휴일 08:30~13:30" — 요일만 있고 시간이 없는
        // 세그먼트는 뒤 세그먼트의 시간을 상속한다(실 데이터의 약 6%가 이 표기).
        for (i in segs.indices.reversed()) {
            val s = segs[i]
            // 쉼표로 떨어져 나온 계절 표기는 뒤 구간의 것이다:
            // "1, 11, 12월 09:00~17:30"(달 나열의 숫자), "10월~03월, 화~일 10:00~17:00"(계절만 적힌 조각)
            if (i + 1 < segs.size && s.isTimeless && s.breakRanges.isEmpty() && !s.isClosedMarker && !hasDaySignal(s.days)) {
                val next = segs[i + 1]
                val bareMonth = BARE_NUMBER.matchEntire(s.raw)?.groupValues?.get(1)?.toInt()?.takeIf { it in 1..12 }
                val carried = when {
                    bareMonth != null && next.season?.months != null -> Season(next.season.months + bareMonth, "")
                    s.season != null && (next.season == null || next.season.months != null) -> mergeSeasons(s.season, next.season)
                    else -> null
                }
                if (carried != null) {
                    segs[i + 1] = next.copy(season = carried)
                    segs.removeAt(i)
                    continue
                }
            }
            val empty = s.isTimeless && s.breakRanges.isEmpty() && !s.isClosedMarker && !s.raw.contains("변동")
            if (empty && i + 1 < segs.size && hasDaySignal(s.days)) {
                val next = segs[i + 1]
                segs[i] = s.copy(
                    openRanges = next.openRanges,
                    openTexts = next.openTexts,
                    alwaysOpen = next.alwaysOpen,
                )
                // "월~금, 09:30~19:00, 토 09:30~16:00" — 요일 없이 시간만 있는 뒤 세그먼트는 이 요일의 시간이다.
                // 따로 두면 "요일 표기 없음 = 매일"로 읽혀 토·일에도 평일 시간이 적용된다.
                if (!next.isTimeless && !hasDaySignal(next.days) && !next.raw.contains("공휴일")) {
                    segs[i] = segs[i].copy(
                        breakRanges = next.breakRanges,
                        breakTexts = next.breakTexts,
                        // "매일 2~4월, 10월 09:00~18:00" — 쉼표로 갈린 달 나열은 한 계절이다
                        season = mergeSeasons(s.season, next.season),
                    )
                    segs.removeAt(i + 1)
                }
            }
        }
        // "화~일 3~10월 09:00~18:00, 11~2월 09:00~17:00" — 요일 없는 계절 구간은 앞 구간과 같은 요일이다.
        // 따로 두면 "요일 표기 없음 = 매일"로 읽혀 쉬는 월요일에도 겨울 시간이 적용된다.
        for (i in 1 until segs.size) {
            val s = segs[i]
            if (s.season != null && !hasDaySignal(s.days) && !s.raw.contains("공휴일")) {
                segs[i] = s.copy(days = segs[i - 1].days)
            }
        }
        return segs
    }

    private fun mergeSeasons(a: Season?, b: Season?): Season? = when {
        a?.months != null && b?.months != null -> Season(a.months + b.months, "")
        else -> a ?: b
    }

    /**
     * 그 요일·달에 적용될 수 있는 구간 조합들. 보통은 하나다.
     *  - 달이 적힌 구간이 그 달에 맞으면 그것만 쓴다(계절 표기 없는 기본 구간을 덮는다).
     *  - 어느 달인지 모르는 계절 표기("하절기"/"동절기")가 있으면 계절마다 하나씩 — 호출부는 조합들의 판정이
     *    같을 때만 답하고 갈리면 판단불가로 둔다. 계절 표기가 하나뿐이면("09:00~18:00, 동절기 09:00~17:00")
     *    나머지 계절은 기본 구간이다.
     */
    private fun scenarios(segments: List<Segment>, day: Int, month: Int): List<List<Segment>> {
        val applies = segments.filter { segmentAppliesToDay(it.days, day) }
        val base = applies.filter { it.season == null }
        val inMonth = applies.filter { it.season?.months?.contains(month) == true }
        if (inMonth.isNotEmpty()) return listOf(inMonth)
        val labels = segments.mapNotNull { s -> s.season?.takeIf { it.months == null }?.label }.distinct()
        if (labels.isEmpty()) return listOf(base)
        val variants = labels.map { label ->
            applies.filter { it.season?.months == null && it.season?.label == label }.ifEmpty { base }
        }
        return if (labels.size == 1) variants + listOf(base) else variants
    }

    /**
     * 운영시간 원문을 요일별 표로 파싱한다(상세 화면 표시용).
     * 어느 요일에도 시간을 배정할 수 없으면(자유 서식·공휴일 전용 등) null —
     * 호출부는 원문을 그대로 표시한다.
     */
    fun weeklySchedule(operatingTime: String?, closedDays: String?): List<DayHours>? {
        if (operatingTime.isNullOrBlank()) return null
        if (!TIME.containsMatchIn(operatingTime) &&
            ALWAYS_OPEN_TABLE.none { operatingTime.contains(it) }
        ) {
            return null
        }
        val segments = parseSegments(operatingTime)
        // 계절마다 시간이 다르면 요일 표 한 장으로 적을 수 없다(합쳐 적으면 긴 쪽 시간만 보인다) → 원문 표시
        if (segments.any { it.season != null }) return null
        val table = (0..6).map { day ->
            val applies = segments.filter { segmentAppliesToDay(it.days, day) }
            // n째주·마지막 주 휴무는 날짜마다 달라 요일 표에 휴무로 적지 않는다(원문 휴무일 표기가 함께 보인다)
            val closed = closedRules(closedDays).any { it.day == day && it.kind == ClosedKind.WEEKLY } ||
                applies.any { it.isClosedMarker }
            val hours = applies.flatMap {
                if (it.alwaysOpen) listOf(ALWAYS_OPEN_LABEL) else it.openTexts
            }.distinct()
            DayHours(
                day = day,
                hours = hours.takeIf { it.isNotEmpty() }?.joinToString(", "),
                breaks = applies.flatMap { it.breakTexts }.distinct(),
                isClosed = closed,
            )
        }
        return if (table.all { it.hours == null }) null else table
    }

    /** true=영업중, false=영업종료/휴무, null=정보없음·판단불가 */
    fun isOpenNow(operatingTime: String?, closedDays: String?, now: LocalDateTime): Boolean? {
        val date = now.toLocalDate()
        val rules = closedRules(closedDays)
        val holidayToday = isFixedHoliday(date)

        if (operatingTime.isNullOrBlank() || !TIME.containsMatchIn(operatingTime)) {
            val closedToday = rules.any { it.closesOn(date) } || (holidayToday && closedOnHoliday(closedDays, date))
            if (closedToday) return false
            if (operatingTime.isNullOrBlank()) return null
            return if (ALWAYS_OPEN.any { operatingTime.contains(it) }) true else null
        }

        val nowMin = now.hour * 60 + now.minute
        val segments = parseSegments(operatingTime)
        // 공휴일 시간을 따로 적은 곳("법정공휴일 09:00~13:00")은 공휴일에 그 구간만 본다
        val holidaySegments = segments.filter { it.days.contains(HOLIDAY) }

        fun scenariosOn(day: LocalDate): List<List<Segment>> =
            if (isFixedHoliday(day) && holidaySegments.isNotEmpty()) listOf(holidaySegments)
            else scenarios(segments, day.dayOfWeek.value - 1, day.monthValue) // 월=0 .. 6=일

        // 공휴일 시간을 적어 둔 곳은 휴무일의 "법정공휴일"보다 그 시간을 따른다(더 구체적인 정보)
        fun closedOn(day: LocalDate): Boolean = rules.any { it.closesOn(day) } ||
            (isFixedHoliday(day) && holidaySegments.isEmpty() && closedOnHoliday(closedDays, day))

        val yesterdayDate = date.minusDays(1)
        val closedToday = closedOn(date)
        val closedYesterday = closedOn(yesterdayDate)
        val todays = scenariosOn(date)
        val yesterdays = scenariosOn(yesterdayDate)
        // 계절 조합이 여럿이면(달을 모르는 "하절기/동절기") 모두 같은 답일 때만 답한다
        val verdicts = todays.indices.map { i ->
            openIn(todays[i], yesterdays.getOrElse(i) { yesterdays.last() }, nowMin, closedToday, closedYesterday)
        }.distinct()
        return verdicts.singleOrNull()
    }

    private fun openIn(
        todays: List<Segment>,
        yesterdays: List<Segment>,
        nowMin: Int,
        closedToday: Boolean,
        closedYesterday: Boolean,
    ): Boolean? {
        // 어젯밤 시작해 자정을 넘긴 영업("금 18:00~02:00" 의 토요일 새벽)은 어제 요일·휴무 기준으로 본다.
        // 오늘이 휴무여도 어젯밤 영업의 연장이면 영업중이다.
        // 어제 요일에 "금 휴진" 같은 휴무 표기가 붙어 있으면 어젯밤 영업 자체가 없었다(오늘 판정과 같은 기준).
        if (!closedYesterday && yesterdays.none { it.isClosedMarker }) {
            val spill = yesterdays
                .flatMap { it.openRanges }
                .any { (open, close) -> nowMin < spillMinutes(open, close) }
            if (spill) return true
        }
        if (closedToday) return false

        if (todays.any { it.isClosedMarker }) return false
        // 브레이크/휴게 구간이 영업 구간과 겹치므로 먼저 확인한다.
        if (todays.any { s -> s.breakRanges.any { inTimeRange(nowMin, it.first, it.second) } }) {
            return false
        }
        for (s in todays) {
            if (s.alwaysOpen) return true
            if (s.openRanges.any { (open, close) -> nowMin >= open && nowMin < todayEnd(open, close) }) return true
        }
        // 오늘 해당하는 세그먼트가 "토 변동"처럼 시간 없는 것뿐이면 판단할 수 없다
        if (todays.isNotEmpty() && todays.all { it.isTimeless }) return null
        // 시간표는 있으나 지금은 영업 구간 밖(오늘 해당 없음 포함)
        return false
    }

    /** 자정을 넘기는 구간인지 — "22:00~02:00", "18:00~25:00", "00:00~00:00"(종일) */
    private fun crossesMidnight(open: Int, close: Int) = close <= open || close > DAY_MINUTES

    /** 시작한 날 안에서의 종료 시각(분) */
    private fun todayEnd(open: Int, close: Int) = if (crossesMidnight(open, close)) DAY_MINUTES else close

    /** 다음 날 새벽으로 넘어간 부분의 종료 시각(분). 넘기지 않으면 0 */
    private fun spillMinutes(open: Int, close: Int) = when {
        close > DAY_MINUTES -> close - DAY_MINUTES
        close <= open -> close
        else -> 0
    }

    private enum class ClosedKind { WEEKLY, NTH_WEEK, LAST_WEEK, IRREGULAR }

    /** 휴무 규칙 하나: [day] 요일(0=월)이 [kind] 방식으로 쉰다. NTH_WEEK 면 [weeks] 번째 그 요일 */
    private data class ClosedRule(val day: Int, val kind: ClosedKind, val weeks: Set<Int> = emptySet()) {
        fun closesOn(date: LocalDate): Boolean {
            if (date.dayOfWeek.value - 1 != day) return false
            val nth = (date.dayOfMonth - 1) / 7 + 1 // 이 달의 몇 번째 그 요일인지
            return when (kind) {
                ClosedKind.WEEKLY -> true
                ClosedKind.NTH_WEEK -> nth in weeks
                ClosedKind.LAST_WEEK -> date.dayOfMonth + 7 > date.lengthOfMonth()
                ClosedKind.IRREGULAR -> false // 격주·변동은 어느 날인지 알 수 없어 휴무로 단정하지 않는다
            }
        }
    }

    // "일요일" 또는 구분자로 둘러싸인 한 글자 요일("매주 토, 일"). "1월1일"·"공휴일"의 월/일은 제외된다.
    private val CLOSED_DAY = Regex("""([월화수목금토일])요일|(?<![^\s,/·(])([월화수목금토일])(?![^\s,/·)])""")

    // "매주 토~일", "월요일~수요일" — 요일 범위. 풀어서 "토, 일" 로 읽는다. "12월~2월"의 월은 숫자가 붙어 제외된다.
    private val CLOSED_DAY_RANGE = Regex(
        """(?<![^\s,/·(])([월화수목금토일])(?:요일)?\s*[~\-]\s*([월화수목금토일])(?:요일)?(?![^\s,/·)])"""
    )

    private fun expandDayRanges(closedDays: String): String = CLOSED_DAY_RANGE.replace(closedDays) { m ->
        val from = WD.indexOf(m.groupValues[1][0])
        val to = WD.indexOf(m.groupValues[2][0])
        val days = if (from <= to) (from..to) else (from..6) + (0..to)
        days.joinToString(", ") { WD[it].toString() }
    }

    // "2, 4째주"·"1째주, 3째주"·"2, 4번째" 의 한 자리 숫자 ("매월 10일, 4째주" 의 10 은 날짜라 제외)
    private val ORDINAL_DIGIT = Regex("""(?<!\d)([1-5])(?!\d)(?=[\d\s,·째주번]*(?:째|번째))""")
    private val ORDINAL_WORD = Regex("""(첫|둘|셋|넷|다섯)\s*(?:째|번째)""")
    private val ORDINAL_WORDS = listOf("첫", "둘", "셋", "넷", "다섯")
    private val SEPARATORS_ONLY = Regex("""[\s,/·]*""")

    /**
     * 휴무일 원문을 요일별 규칙으로 나눈다. 요일 앞의 문맥(직전 요일 이후 텍스트)으로 방식을 정한다:
     * "2, 4째주"·"첫째"·"2번째" → n째주, "마지막" → 마지막 주, "격주"·"변동" → 판단 안 함, 그 밖은 매주.
     * "격주 일, 월"·"매주 토, 일" 처럼 구분자만 사이에 둔 요일은 앞 요일의 방식을 이어받는다.
     * 요일 뒤에 "(넷째주 제외)"·"변동" 이 붙으면 판단하지 않는다.
     */
    private fun closedRules(original: String?): List<ClosedRule> {
        if (original.isNullOrBlank() || original.contains("무휴")) return emptyList()
        val closedDays = expandDayRanges(original)
        val rules = mutableListOf<ClosedRule>()
        var prevEnd = 0
        var prev: ClosedRule? = null
        for (m in CLOSED_DAY.findAll(closedDays)) {
            val letter = (m.groups[1] ?: m.groups[2])!!.value[0]
            val context = closedDays.substring(prevEnd, m.range.first)
            val after = closedDays.substring(m.range.last + 1).substringBefore(',')
            val qualified = closedKindOf(context)
            var rule = when {
                qualified != null -> qualified.copy(day = WD.indexOf(letter))
                prev != null && SEPARATORS_ONLY.matches(context) -> prev.copy(day = WD.indexOf(letter))
                else -> ClosedRule(WD.indexOf(letter), ClosedKind.WEEKLY)
            }
            if (after.contains("제외") || after.contains("변동")) rule = rule.copy(kind = ClosedKind.IRREGULAR)
            rules += rule
            prev = rule
            prevEnd = m.range.last + 1
        }
        return rules
    }

    /** 요일 앞 문맥의 휴무 방식. 방식을 나타내는 표기가 없으면 null(매주 또는 앞 요일 상속) */
    private fun closedKindOf(context: String): ClosedRule? {
        if (context.contains("격주") || context.contains("변동")) return ClosedRule(0, ClosedKind.IRREGULAR)
        if (context.contains("마지막")) return ClosedRule(0, ClosedKind.LAST_WEEK)
        val weeks = ORDINAL_DIGIT.findAll(context).map { it.groupValues[1].toInt() }.toSet() +
            ORDINAL_WORD.findAll(context).map { ORDINAL_WORDS.indexOf(it.groupValues[1]) + 1 }.toSet()
        if (weeks.isNotEmpty()) return ClosedRule(0, ClosedKind.NTH_WEEK, weeks)
        if (context.contains("매주")) return ClosedRule(0, ClosedKind.WEEKLY)
        return null
    }

    /** 요일 신호(매일/평일/주말/요일 문자)가 있는지. "공휴일"의 '일'은 요일이 아니므로 제거 후 판단. */
    private fun hasDaySignal(seg: String): Boolean {
        val s = seg.replace("공휴일", "")
        if (s.contains("매일") || s.contains("평일") || s.contains("주말")) return true
        return dayLetters(s).isNotEmpty()
    }

    private val HANGUL_WORD = Regex("""[가-힣]+""")

    /**
     * 시간 표기 앞의 요일 문자들 (시간이 없으면 세그먼트 전체에서).
     * 요일 글자로만 된 낱말("월", "월수금", "토요일")만 센다 — "일반진료 10:00~20:00" 의 '일'을 일요일로 읽으면
     * 월~토가 쉬는 날이 된다.
     */
    private fun dayLetters(s: String): String {
        val digitIdx = s.indexOfFirst { it.isDigit() }
        val dayPart = if (digitIdx >= 0) s.substring(0, digitIdx) else s
        return HANGUL_WORD.findAll(dayPart)
            .map { it.value.replace("요일", "") }
            .filter { word -> word.isNotEmpty() && word.all { it in WD } }
            .joinToString("")
    }

    private fun segmentAppliesToDay(seg: String, day: Int): Boolean {
        // "공휴일"의 '일'이 요일 추출에서 일요일로 오인되지 않게 제거하되,
        // "주말·공휴일 10:00~18:00"처럼 요일과 병기된 경우는 요일 쪽으로 판정한다.
        val hasHoliday = seg.contains("공휴일")
        val s = seg.replace("공휴일", "")
        if (s.contains("매일")) return true
        if (s.contains("평일")) return day in 0..4
        if (s.contains("주말")) return day in 5..6
        DAY_RANGE.find(s)?.let { m ->
            val a = WD.indexOf(m.groupValues[1][0])
            val b = WD.indexOf(m.groupValues[2][0])
            return if (a <= b) day in a..b else (day >= a || day <= b)
        }
        val days = dayLetters(s)
        if (days.isNotEmpty()) return days.any { WD.indexOf(it) == day }
        // 요일 표기가 전혀 없으면: 공휴일 전용 구간은 특정 요일이 아니므로 제외, 그 외엔 매일로 간주
        return !hasHoliday
    }

    private fun inTimeRange(now: Int, open: Int, close: Int): Boolean =
        if (close > open) now in open until close
        else now >= open || now < close // 자정을 넘기는 영업시간
}
