package com.kharmine.common.application.time;

import java.util.TimeZone;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

/**
 * JVM 기본 시간대가 UTC가 아니면 시작을 막는다. Spring Batch 메타데이터 시각이 JVM 기본 시간대로
 * 저장되기 때문이다 (DB 9.2). {@code -Duser.timezone=UTC}로 띄운다.
 */
@Component
public class UtcTimeZoneGuard implements InitializingBean {

    @Override
    public void afterPropertiesSet() {
        TimeZone zone = TimeZone.getDefault();
        if (zone.getRawOffset() != 0 || zone.useDaylightTime()) {
            throw new IllegalStateException(
                    "JVM default time zone must be UTC but was " + zone.getID() + ". Start with -Duser.timezone=UTC.");
        }
    }
}
