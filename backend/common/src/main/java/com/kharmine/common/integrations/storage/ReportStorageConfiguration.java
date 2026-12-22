package com.kharmine.common.integrations.storage;

import com.kharmine.common.application.report.ReportBodyStore;
import java.net.URI;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;

/**
 * 리포트 저장소 연결 (ARCH 5.1). 버킷이 설정된 프로세스(api·worker)에만 생긴다. admin에는 권한도 빈도 없다.
 * 자격 증명은 SDK 기본 공급자 체인에서만 온다(운영은 IAM 역할, 로컬은 컨테이너 환경 변수).
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "kharmine.report-storage.bucket")
public class ReportStorageConfiguration {

    /** 연결 2초, 읽기 5초 (ARCH 5.1). 저장소가 느리면 요청 스레드를 오래 잡지 않고 503으로 끝낸다. */
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(5);

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    S3Client reportStorageS3Client(
            @Value("${kharmine.report-storage.region}") String region,
            @Value("${kharmine.report-storage.endpoint:}") String endpoint) {
        S3ClientBuilder builder = S3Client.builder()
                .region(Region.of(region))
                .httpClientBuilder(UrlConnectionHttpClient.builder()
                        .connectionTimeout(CONNECT_TIMEOUT)
                        .socketTimeout(READ_TIMEOUT))
                // 우리가 SHA-256을 직접 보낸다. SDK가 따로 붙이는 체크섬(청크 전송)은 호환 서버가 받지 못할 수 있다.
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .overrideConfiguration(config -> config
                        .apiCallAttemptTimeout(READ_TIMEOUT.plus(CONNECT_TIMEOUT))
                        .apiCallTimeout(Duration.ofSeconds(15)));
        if (!endpoint.isBlank()) {
            // S3 호환 서버(로컬·테스트)는 경로 방식 주소를 쓴다.
            builder.endpointOverride(URI.create(endpoint)).forcePathStyle(true);
        }
        return builder.build();
    }

    @Bean
    @ConditionalOnMissingBean(ReportBodyStore.class)
    ReportBodyStore reportBodyStore(S3Client client, @Value("${kharmine.report-storage.bucket}") String bucket) {
        return new S3ReportBodyStore(client, bucket);
    }
}
