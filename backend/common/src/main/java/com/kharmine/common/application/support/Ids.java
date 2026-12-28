package com.kharmine.common.application.support;

import com.kharmine.common.domain.id.UuidV7;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** 새 식별자(UUIDv7)를 만든다. 시각은 주입한 Clock에서 얻는다. */
@Component
public class Ids {

    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public Ids(Clock clock) {
        this.clock = clock;
    }

    public UUID next() {
        return UuidV7.generate(clock.instant(), random);
    }
}
