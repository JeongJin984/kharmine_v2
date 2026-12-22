package com.kharmine.common.domain.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.common.application.identity.LoginRateLimiter;
import com.kharmine.common.application.identity.OneTimeTokens;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.id.UuidV7;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 계정 입력 규칙 (SPEC 5장)과 식별자·토큰·요청 제한의 단위 테스트. */
class IdentityRulesTest {

    @Test
    void emailIsTrimmedAndNormalizedForComparison() {
        EmailAddress email = EmailAddress.parse("  Jay.Kim@Example.COM ");
        assertThat(email.value()).isEqualTo("Jay.Kim@Example.COM");
        assertThat(email.normalized()).isEqualTo("jay.kim@example.com");
        // 전각 문자는 NFKC로 같은 값이 된다.
        assertThat(EmailAddress.parse("ｊａｙ@example.com").normalized()).isEqualTo("jay@example.com");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "no-at-sign", "a@b", "a b@example.com", "@example.com", "a@@example.com x"})
    void malformedEmailIsRejected(String raw) {
        assertThatThrownBy(() -> EmailAddress.parse(raw)).isInstanceOf(DomainException.class);
    }

    @Test
    void nicknameLengthCountsCharactersNotBytes() {
        assertThat(Nickname.parse("가나").value()).isEqualTo("가나");
        assertThat(Nickname.parse("  투자자  ").value()).isEqualTo("투자자");
        assertThat(Nickname.parse("가".repeat(20)).value()).hasSize(20);
        // 이모지 하나는 한 글자로 센다.
        assertThatCode(() -> Nickname.parse("😀a")).doesNotThrowAnyException();
        assertThat(Nickname.parse("Jay").normalized()).isEqualTo(Nickname.parse("ＪＡＹ").normalized());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "a", "가", " a ", "ab\u0000", "a\u200Bb", "a\nb", "a\u202Eb"})
    void nicknameThatIsTooShortOrHasHiddenCharactersIsRejected(String raw) {
        assertThatThrownBy(() -> Nickname.parse(raw)).isInstanceOf(DomainException.class);
    }

    @Test
    void nicknameLongerThanTwentyCharactersIsRejected() {
        assertThatThrownBy(() -> Nickname.parse("가".repeat(21))).isInstanceOf(DomainException.class);
    }

    @Test
    void passwordMustBeTwelveToOneHundredTwentyEightCharactersUntrimmed() {
        assertThatCode(() -> PasswordPolicy.validate("a".repeat(12))).doesNotThrowAnyException();
        assertThatCode(() -> PasswordPolicy.validate("a".repeat(128))).doesNotThrowAnyException();
        assertThatCode(() -> PasswordPolicy.validate("  10chars!!  ".substring(0, 12))).doesNotThrowAnyException();
        assertThatThrownBy(() -> PasswordPolicy.validate("a".repeat(11))).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> PasswordPolicy.validate("a".repeat(129))).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> PasswordPolicy.validate(null)).isInstanceOf(DomainException.class);
    }

    @Test
    void userAccountDoesNotPrintEmailOrHash() {
        UserAccount account = new UserAccount(
                UUID.randomUUID(), "jay@example.com", "jay@example.com", "$argon2id$secret", "jay",
                AccountStatus.ACTIVE, null, 0, 0, Instant.EPOCH);
        assertThat(account.toString()).doesNotContain("jay@example.com").doesNotContain("argon2");
    }

    @Test
    void uuidV7SortsByCreationTimeWhenStoredAsBytes() {
        SecureRandom random = new SecureRandom();
        Instant base = Instant.parse("2026-12-21T14:59:00Z");
        List<byte[]> stored = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            UUID id = UuidV7.generate(base.plusMillis(i), random);
            assertThat(id.version()).isEqualTo(7);
            assertThat(id.variant()).isEqualTo(2);
            assertThat(UuidV7.fromBytes(UuidV7.toBytes(id))).isEqualTo(id);
            stored.add(UuidV7.toBytes(id));
        }
        List<byte[]> sorted = new ArrayList<>(stored);
        sorted.sort(Arrays::compareUnsigned);
        assertThat(sorted).containsExactlyElementsOf(stored);
    }

    @Test
    void oneTimeTokensAreUnguessableAndStoredAsHash() {
        String first = OneTimeTokens.newToken();
        String second = OneTimeTokens.newToken();
        assertThat(first).isNotEqualTo(second).hasSizeGreaterThanOrEqualTo(43).matches("[A-Za-z0-9_-]+");
        assertThat(OneTimeTokens.hash(first)).hasSize(64).isNotEqualTo(first).isEqualTo(OneTimeTokens.hash(first));
    }

    @Test
    void loginRateLimiterBlocksAfterTenFailuresAndRecoversAfterFifteenMinutes() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-21T14:59:00Z"));
        Clock clock = new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        LoginRateLimiter limiter = new LoginRateLimiter(clock, 10);

        for (int i = 0; i < 9; i++) {
            limiter.recordFailure("account:x");
            now.updateAndGet(t -> t.plusSeconds(10));
        }
        assertThat(limiter.retryAfterSeconds("account:x")).isEmpty();
        limiter.recordFailure("account:x");
        assertThat(limiter.retryAfterSeconds("account:x")).isPresent();
        // 다른 키는 영향이 없다.
        assertThat(limiter.retryAfterSeconds("account:y")).isEmpty();
        long retryAfter = limiter.retryAfterSeconds("account:x").getAsLong();
        assertThat(retryAfter).isBetween(13 * 60L, 15 * 60L + 1);

        // 가장 오래된 실패가 창을 벗어나면 다시 시도할 수 있다(무기한 잠금 없음).
        now.updateAndGet(t -> t.plus(Duration.ofSeconds(retryAfter)));
        assertThat(limiter.retryAfterSeconds("account:x")).isEmpty();
    }
}
