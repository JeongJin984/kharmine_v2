package com.kharmine.common.integrations.storage;

import com.kharmine.common.application.report.ReportBodyStore;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteMarkerEntry;
import software.amazon.awssdk.services.s3.model.ListObjectVersionsResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.ObjectVersion;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * S3(또는 S3 호환 서버)에 리포트 본문을 둔다 (ARCH 5.1, DB 6.1).
 *
 * <ul>
 *   <li>쓰기는 조건부({@code If-None-Match: *})라 같은 키를 덮어쓰지 못한다.</li>
 *   <li>SHA-256 체크섬을 함께 보내 전송 중 손상을 저장소가 거절하게 하고, 메타데이터에도 남긴다.</li>
 *   <li>삭제는 버전 관리 버킷에서 모든 버전과 삭제 표시까지 지운다.</li>
 * </ul>
 * 자격 증명은 SDK 기본 공급자 체인(환경·IAM 역할)에서만 온다. 코드·설정·로그에 두지 않는다.
 */
public class S3ReportBodyStore implements ReportBodyStore {

    private static final String CONTENT_TYPE = "text/markdown; charset=utf-8";

    private final S3Client s3;
    private final String bucket;

    public S3ReportBodyStore(S3Client s3, String bucket) {
        this.s3 = s3;
        this.bucket = bucket;
    }

    @Override
    public void put(String objectKey, byte[] body, String sha256Hex) {
        String checksum = Base64.getEncoder().encodeToString(HexFormat.of().parseHex(sha256Hex));
        try {
            s3.putObject(
                    request -> request.bucket(bucket)
                            .key(objectKey)
                            .contentType(CONTENT_TYPE)
                            .metadata(Map.of("sha256", sha256Hex))
                            .checksumSHA256(checksum)
                            .ifNoneMatch("*"),
                    RequestBody.fromBytes(body));
        } catch (S3Exception e) {
            if (e.statusCode() == 412 || e.statusCode() == 409) {
                throw new ObjectAlreadyExistsException();
            }
            throw new StorageUnavailableException("put", e);
        } catch (SdkException e) {
            throw new StorageUnavailableException("put", e);
        }
    }

    @Override
    public byte[] get(String objectKey) {
        try {
            return s3.getObjectAsBytes(request -> request.bucket(bucket).key(objectKey)).asByteArray();
        } catch (NoSuchKeyException e) {
            throw new ObjectMissingException();
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                throw new ObjectMissingException();
            }
            throw new StorageUnavailableException("get", e);
        } catch (SdkException e) {
            throw new StorageUnavailableException("get", e);
        }
    }

    @Override
    public void delete(String objectKey) {
        try {
            String keyMarker = null;
            String versionMarker = null;
            boolean more = true;
            while (more) {
                String nextKey = keyMarker;
                String nextVersion = versionMarker;
                ListObjectVersionsResponse page = s3.listObjectVersions(request -> request.bucket(bucket)
                        .prefix(objectKey)
                        .keyMarker(nextKey)
                        .versionIdMarker(nextVersion));
                List<String> versionIds = new ArrayList<>();
                for (ObjectVersion version : page.versions()) {
                    // prefix 조회라 다른 키가 섞일 수 있다. 정확히 같은 키만 지운다.
                    if (objectKey.equals(version.key())) {
                        versionIds.add(version.versionId());
                    }
                }
                for (DeleteMarkerEntry marker : page.deleteMarkers()) {
                    if (objectKey.equals(marker.key())) {
                        versionIds.add(marker.versionId());
                    }
                }
                for (String versionId : versionIds) {
                    s3.deleteObject(request -> request.bucket(bucket).key(objectKey).versionId(versionId));
                }
                more = Boolean.TRUE.equals(page.isTruncated());
                keyMarker = page.nextKeyMarker();
                versionMarker = page.nextVersionIdMarker();
            }
            // 버전 관리가 꺼진 버킷(또는 버전 목록에 안 잡힌 객체)도 지워지게 한다.
            s3.deleteObject(request -> request.bucket(bucket).key(objectKey));
        } catch (SdkException e) {
            throw new StorageUnavailableException("delete", e);
        }
    }
}
