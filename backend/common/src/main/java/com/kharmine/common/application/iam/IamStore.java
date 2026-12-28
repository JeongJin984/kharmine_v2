package com.kharmine.common.application.iam;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** 권한 조회와 그룹 소속 변경. 구현은 persistence 패키지. */
public interface IamStore {

    record GroupRef(UUID id, String code, boolean builtIn) {
    }

    /** 소속 그룹 역할 권한의 합집합. */
    Set<String> permissionsOf(UUID userId);

    Set<String> permissionsOfGroup(UUID groupId);

    Set<String> groupCodesOf(UUID userId);

    Optional<GroupRef> findGroupByCode(String code);

    Optional<GroupRef> findGroupById(UUID id);

    /** iam_guard 행을 잠근다(SELECT … FOR UPDATE). IAM 변경 트랜잭션의 첫 문장이어야 한다. */
    void lockGuard();

    /** {@code iam:manage}를 가진 ACTIVE 사용자 수. */
    int countActiveIamManagers();

    /** 이미 소속이면 false. */
    boolean addMember(UUID groupId, UUID userId, Instant now);

    /** 소속이 아니었으면 false. */
    boolean removeMember(UUID groupId, UUID userId);

}
