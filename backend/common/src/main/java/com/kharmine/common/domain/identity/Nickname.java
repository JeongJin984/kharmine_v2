package com.kharmine.common.domain.identity;

import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import java.text.Normalizer;
import java.util.Locale;

/** 닉네임: 2~20자, 제어문자 금지, 정규화 값(NFKC + 소문자)으로 고유성을 본다 (SPEC 5장). */
public record Nickname(String value, String normalized) {

    public static final int MIN_LENGTH = 2;
    public static final int MAX_LENGTH = 20;

    public static Nickname parse(String raw) {
        if (raw == null) {
            throw invalid();
        }
        String value = raw.strip();
        int length = value.codePointCount(0, value.length());
        if (length < MIN_LENGTH || length > MAX_LENGTH) {
            throw invalid();
        }
        boolean hasHiddenCharacter = value.codePoints().anyMatch(cp -> {
            int type = Character.getType(cp);
            return type == Character.CONTROL
                    || type == Character.FORMAT
                    || type == Character.LINE_SEPARATOR
                    || type == Character.PARAGRAPH_SEPARATOR
                    || type == Character.UNASSIGNED
                    || type == Character.PRIVATE_USE
                    || type == Character.SURROGATE;
        });
        if (hasHiddenCharacter) {
            throw invalid();
        }
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return new Nickname(value, normalized);
    }

    private static DomainException invalid() {
        return new DomainException(
                ErrorCode.INVALID_REQUEST, "닉네임은 2~20자여야 하며 보이지 않는 문자를 쓸 수 없습니다.");
    }
}
