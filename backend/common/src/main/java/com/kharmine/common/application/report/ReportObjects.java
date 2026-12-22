package com.kharmine.common.application.report;

import com.kharmine.common.application.identity.OneTimeTokens;
import com.kharmine.common.application.ops.Telemetry;
import com.kharmine.common.application.report.ReportBodyStore.ObjectAlreadyExistsException;
import com.kharmine.common.application.report.ReportBodyStore.StorageUnavailableException;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 리포트 본문 파일의 발행 순서와 무결성 (DB 6.1).
 *
 * <ol>
 *   <li>{@link #reserve}: {@code report_object}에 PENDING 행을 넣고 <b>바로 커밋</b>한다.</li>
 *   <li>{@link #upload}: 저장소에 올린다. 실패하면 503이고, PENDING 행은 정리 작업이 지운다.</li>
 *   <li>{@link #attach}: 호출자의 트랜잭션에서 리비전(또는 계획 버전) 행과 함께 ATTACHED로 바꾼다.</li>
 * </ol>
 * DB 행이 먼저 있고 파일이 없는 발행본은 만들지 않는다. 읽을 때는 해시를 다시 확인한다.
 */
@Component
public class ReportObjects {

    /** 삭제 예약 뒤 실제로 지우기까지의 기간. DB 백업 보관 기간 이상이어야 한다. */
    public static final Duration DELETE_AFTER = Duration.ofDays(30);

    public interface Store {

        void insertPending(String objectKey, UUID ownerUserId, String sha256, int byteSize, Instant now);

        void attach(String objectKey, Instant now);

        void markDeletePending(List<String> objectKeys, Instant deleteAfter);

        /** 그 사용자의 아직 지우지 않은 파일 전부(연결되지 않은 PENDING 포함). */
        void markDeletePendingOfOwner(UUID ownerUserId, Instant deleteAfter);

        /** 지울 파일: 기한이 지난 DELETE_PENDING과, 오래 연결되지 않은 PENDING. */
        List<String> collectable(Instant now, Instant pendingBefore, int limit);

        /** 아직 지울 상태일 때만 DELETED로 바꾼다(그 사이 연결된 PENDING은 건드리지 않는다). */
        boolean markDeleted(String objectKey, Instant now);
    }

    public record Reserved(String objectKey, byte[] bytes, String sha256) {
    }

    private final Store store;
    private final ObjectProvider<ReportBodyStore> bodies;
    private final Clock clock;

    public ReportObjects(Store store, ObjectProvider<ReportBodyStore> bodies, Clock clock) {
        this.store = store;
        this.bodies = bodies;
        this.clock = clock;
    }

    /**
     * @param kind {@code plan}(투자 논리) 또는 {@code report}(추가 리포트)
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Reserved reserve(UUID ownerUserId, String kind, String markdown) {
        byte[] bytes = (markdown == null ? "" : markdown).getBytes(StandardCharsets.UTF_8);
        String sha256 = sha256(bytes);
        // 키에는 새 UUID만 쓴다. 사용자·포트폴리오·제목을 넣지 않고, 다시 쓰지도 않는다.
        String objectKey = "reports/v1/" + kind + "/" + UUID.randomUUID() + ".md";
        store.insertPending(objectKey, ownerUserId, sha256, bytes.length, clock.instant());
        return new Reserved(objectKey, bytes, sha256);
    }

    public void upload(Reserved reserved) {
        try {
            bodies().put(reserved.objectKey(), reserved.bytes(), reserved.sha256());
        } catch (StorageUnavailableException | ObjectAlreadyExistsException e) {
            Telemetry.reportStorageError("put");
            throw unavailable();
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void attach(Reserved reserved) {
        store.attach(reserved.objectKey(), clock.instant());
    }

    /** 본문을 읽고 해시를 확인한다. 다르면 본문을 돌려주지 않는다. */
    public String read(String objectKey, String expectedSha256) {
        byte[] bytes;
        try {
            bytes = bodies().get(objectKey);
        } catch (StorageUnavailableException e) {
            Telemetry.reportStorageError("get");
            throw unavailable();
        } catch (ReportBodyStore.ObjectMissingException e) {
            Telemetry.reportStorageError("get");
            throw integrityFailed();
        }
        if (!sha256(bytes).equals(expectedSha256)) {
            throw integrityFailed();
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void scheduleDeletion(List<String> objectKeys) {
        if (!objectKeys.isEmpty()) {
            store.markDeletePending(objectKeys, clock.instant().plus(DELETE_AFTER));
        }
    }

    /** 탈퇴: 그 사용자의 본문 파일을 모두 삭제 예약한다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void scheduleDeletionOfOwner(UUID ownerUserId) {
        store.markDeletePendingOfOwner(ownerUserId, clock.instant().plus(DELETE_AFTER));
    }

    public record GcResult(int deleted, int failed) {
    }

    /** 연결되지 않은 채 이 시간이 지난 업로드는 버린다. */
    public static final Duration ORPHAN_AFTER = Duration.ofHours(24);

    /**
     * 정리(REPORT_STORAGE_GC): 기한이 지난 삭제 예약분과 오래 연결되지 않은 업로드의 파일을 버전까지 지운다.
     * 기한이 안 된 것은 남긴다. 저장소 오류가 난 파일은 그대로 두고 다음 실행에서 다시 시도한다.
     */
    public GcResult collectGarbage(int limit) {
        Instant now = clock.instant();
        int deleted = 0;
        int failed = 0;
        for (String objectKey : store.collectable(now, now.minus(ORPHAN_AFTER), limit)) {
            try {
                bodies().delete(objectKey);
            } catch (StorageUnavailableException | DomainException e) {
                Telemetry.reportStorageError("delete");
                failed++;
                continue;
            }
            if (store.markDeleted(objectKey, clock.instant())) {
                deleted++;
            }
        }
        return new GcResult(deleted, failed);
    }

    private ReportBodyStore bodies() {
        ReportBodyStore available = bodies.getIfAvailable();
        if (available == null) {
            // 이 프로세스(admin 등)에는 저장소 권한이 없다.
            throw unavailable();
        }
        return available;
    }

    private static DomainException integrityFailed() {
        return new DomainException(
                ErrorCode.REPORT_INTEGRITY_FAILED, "리포트 파일을 확인하지 못해 본문을 표시할 수 없습니다.");
    }

    private static DomainException unavailable() {
        return new DomainException(
                ErrorCode.REPORT_STORAGE_UNAVAILABLE, "리포트 저장소에 연결할 수 없습니다. 잠시 후 다시 시도하세요.");
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 문자열 해시가 필요한 곳(입력 해시 등)에서 쓴다. */
    public static String sha256(String text) {
        return OneTimeTokens.sha256Hex(text);
    }
}
