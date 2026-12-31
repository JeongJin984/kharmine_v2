package com.kharmine.admin.web.support;

import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 화면 표시용 서식. 저장은 UTC이고, 운영 화면은 서울 시각(KST)으로 보여 주고 받는다(admin SPEC A6 시간대 Asia/Seoul).
 * 템플릿에서는 {@code ${@fmt.dt(value)}}로 쓴다.
 */
@Component("fmt")
public class AdminFormat {

    public static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final DateTimeFormatter SECONDS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter INPUT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");

    private final Clock clock;

    AdminFormat(Clock clock) {
        this.clock = clock;
    }

    private static final Map<String, String> JOB_TYPES = Map.of(
            "PRICE_REFRESH", "화면 시세 갱신",
            "PRICE_SYNC", "전체 시세 갱신",
            "INSTRUMENT_SYNC", "종목 마스터 갱신",
            "PORTFOLIO_RECALCULATE", "평가 재계산",
            "BADGE_REBUILD", "라벨 재생성",
            "REPORT_STORAGE_GC", "리포트 파일 정리",
            "ACCOUNT_DELETION", "탈퇴 처리",
            "HOUSEKEEPING", "정리 작업",
            "DAILY_CLOSE_SYNC", "일별 종가 갱신");

    private static final Map<String, String> TRIGGERS = Map.of(
            "SCHEDULE", "정기", "PAGE_OPEN", "화면 열기", "BUTTON", "갱신 버튼", "ADMIN", "수동", "SYSTEM", "시스템");

    /** 작업 유형 이름(코드는 그대로 함께 보여 준다). */
    public String jobType(Object type) {
        String code = type == null ? "" : type.toString();
        return JOB_TYPES.getOrDefault(code, code);
    }

    public String trigger(Object trigger) {
        String code = trigger == null ? "" : trigger.toString();
        return TRIGGERS.getOrDefault(code, code);
    }

    /** 실행 시간(시작~종료). 끝나지 않았으면 "진행 중". */
    public String duration(Instant start, Instant end) {
        if (start == null) {
            return "–";
        }
        if (end == null) {
            return "진행 중";
        }
        long seconds = java.time.Duration.between(start, end).toSeconds();
        return seconds < 60 ? seconds + "초" : (seconds / 60) + "분 " + (seconds % 60) + "초";
    }

    /** 아직 지나지 않은 시각인지(예: 커뮤니티 제한이 지금 걸려 있는지). */
    public boolean future(Instant value) {
        return value != null && value.isAfter(clock.instant());
    }

    public String dt(Instant value) {
        return value == null ? "–" : DATE_TIME.format(value.atZone(ZONE));
    }

    public String dts(Instant value) {
        return value == null ? "–" : SECONDS.format(value.atZone(ZONE));
    }

    public String date(Instant value) {
        return value == null ? "–" : DATE.format(value.atZone(ZONE));
    }

    /** {@code <input type="datetime-local">} 값(KST). */
    public String input(Instant value) {
        return value == null ? "" : INPUT.format(value.atZone(ZONE));
    }

    public static Instant parseDateTime(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(value.strip(), INPUT).atZone(ZONE).toInstant();
        } catch (DateTimeParseException e) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "날짜·시각 형식이 올바르지 않습니다.", Map.of("field", field));
        }
    }

    /** 날짜(KST)의 시작 시각. {@code endExclusive}면 다음 날 시작. */
    public static Instant parseDate(String value, boolean endExclusive) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            LocalDate date = LocalDate.parse(value.strip());
            return (endExclusive ? date.plusDays(1) : date).atStartOfDay(ZONE).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
