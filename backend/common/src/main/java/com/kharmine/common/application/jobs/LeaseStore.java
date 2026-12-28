package com.kharmine.common.application.jobs;

import java.time.Duration;
import java.time.Instant;
import java.util.OptionalLong;

/**
 * 업무 잠금 (DB 9.1 resource_lease, ARCH 12.3). 같은 종류의 작업이 동시에 하나만 돌게 한다.
 * 얻을 때마다 fencing token이 커지고, 결과를 반영하기 직전에 아직 내 것인지 확인한다.
 * Spring Batch의 실행 상태와는 별개다.
 */
public interface LeaseStore {

    String PRICE_SYNC = "PRICE_SYNC";

    /** 비어 있거나 만료됐거나 이미 내 것이면 얻는다(연장 포함). 얻었으면 fencing token. */
    OptionalLong acquire(String resourceType, String ownerToken, Instant now, Duration lease);

    boolean isHeldBy(String resourceType, String ownerToken, Instant now);

    void release(String resourceType, String ownerToken);
}
