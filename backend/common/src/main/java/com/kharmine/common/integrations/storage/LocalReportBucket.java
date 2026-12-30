package com.kharmine.common.integrations.storage;

import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.BucketVersioningStatus;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * 로컬·테스트의 S3 호환 서버에 리포트 버킷을 만들고 버전 관리를 켠다 (DB 6.1).
 * 끝점이 따로 지정된 경우에만 빈이 생긴다. 실제 AWS 버킷은 여기서 만들지 않는다
 * (정책·암호화·퍼블릭 차단을 함께 다뤄야 하므로 scripts/ops/aws/create-report-bucket.sh와 운영 절차로 만든다).
 */
public class LocalReportBucket {

    private final S3Client s3;
    private final String bucket;

    public LocalReportBucket(S3Client s3, String bucket) {
        this.s3 = s3;
        this.bucket = bucket;
    }

    /**
     * @return 버킷이 준비됐으면 true. 저장소에 닿지 못했으면 false
     */
    public boolean ensure() {
        try {
            boolean exists;
            try {
                s3.headBucket(request -> request.bucket(bucket));
                exists = true;
            } catch (NoSuchBucketException e) {
                exists = false;
            } catch (S3Exception e) {
                if (e.statusCode() != 404) {
                    throw e;
                }
                exists = false;
            }
            if (!exists) {
                s3.createBucket(request -> request.bucket(bucket));
            }
            s3.putBucketVersioning(request -> request.bucket(bucket)
                    .versioningConfiguration(config -> config.status(BucketVersioningStatus.ENABLED)));
            return true;
        } catch (SdkException e) {
            return false;
        }
    }
}
