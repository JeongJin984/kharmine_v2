package com.kharmine.core.seed;

import com.kharmine.common.integrations.storage.LocalReportBucket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 로컬 S3 호환 서버에 리포트 버킷을 준비한다. 끝점이 지정되지 않았으면(실제 AWS 포함) 아무것도 하지 않는다.
 * 저장소가 없어도 나머지 데모 데이터는 넣는다. 그때는 리포트 발행·열람만 503이 된다.
 */
@Component
@Profile(SeedConfiguration.PROFILE)
@Order(5)
class ReportBucketSeeder implements DevSeeder {

    private static final Logger log = LoggerFactory.getLogger(ReportBucketSeeder.class);

    private final ObjectProvider<LocalReportBucket> bucket;

    ReportBucketSeeder(ObjectProvider<LocalReportBucket> bucket) {
        this.bucket = bucket;
    }

    @Override
    public String name() {
        return "local report bucket";
    }

    @Override
    public void seed() {
        LocalReportBucket local = bucket.getIfAvailable();
        if (local == null) {
            log.info("No local report storage endpoint is configured. Bucket was not created.");
        } else if (local.ensure()) {
            log.info("Local report bucket is ready.");
        } else {
            log.warn("Local report storage is not reachable. Reports cannot be published.");
        }
    }
}
