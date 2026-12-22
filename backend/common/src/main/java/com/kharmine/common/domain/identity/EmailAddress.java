package com.kharmine.common.domain.identity;

import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** 이메일: 앞뒤 공백을 떼고, 비교용 정규화 값(NFKC + 소문자)으로 고유성을 본다 (SPEC 5장). */
public record EmailAddress(String value, String normalized) {

    private static final int MAX_LENGTH = 254;
    private static final Pattern SHAPE = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

    public static EmailAddress parse(String raw) {
        if (raw == null) {
            throw invalid();
        }
        String value = raw.strip();
        if (value.isEmpty() || value.length() > MAX_LENGTH || !SHAPE.matcher(value).matches()) {
            throw invalid();
        }
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return new EmailAddress(value, normalized);
    }

    private static DomainException invalid() {
        return new DomainException(ErrorCode.INVALID_REQUEST, "이메일 주소 형식이 올바르지 않습니다.");
    }
}
