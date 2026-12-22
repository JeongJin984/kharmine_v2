package com.kharmine.common.integrations.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.common.application.report.ReportBodyStore.ObjectAlreadyExistsException;
import com.kharmine.common.application.report.ReportBodyStore.ObjectMissingException;
import com.kharmine.common.application.report.ReportBodyStore.StorageUnavailableException;
import com.kharmine.common.application.report.ReportObjects;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.BucketVersioningStatus;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;

/**
 * 리포트 저장소의 S3 프로토콜 확인 (AT-77·78의 저장소 쪽, TEST 6장).
 * Compose와 같은 이미지·버전의 S3 호환 컨테이너에 운영과 같은 클라이언트 설정으로 붙는다.
 */
class S3ReportBodyStoreIT {

    /** compose.yaml의 objectstore와 같은 이미지·버전. */
    private static final DockerImageName IMAGE = DockerImageName.parse("chrislusf/seaweedfs:4.59");
    private static final String BUCKET = "kharmine-reports-test";
    private static final String ACCESS_KEY = "test-access-" + UUID.randomUUID();
    private static final String SECRET_KEY = "test-secret-" + UUID.randomUUID();

    @SuppressWarnings("resource")
    private static final GenericContainer<?> STORE = new GenericContainer<>(IMAGE)
            .withEnv("AWS_ACCESS_KEY_ID", ACCESS_KEY)
            .withEnv("AWS_SECRET_ACCESS_KEY", SECRET_KEY)
            .withExposedPorts(8333)
            .waitingFor(Wait.forHttp("/").forPort(8333).forStatusCode(403).forStatusCode(200)
                    .withStartupTimeout(Duration.ofMinutes(2)));

    private static S3Client client;
    private static S3ReportBodyStore store;

    @BeforeAll
    static void start() {
        STORE.start();
        String endpoint = "http://" + STORE.getHost() + ":" + STORE.getMappedPort(8333);
        client = ReportStorageConfiguration.build(
                "us-east-1", endpoint,
                StaticCredentialsProvider.create(AwsBasicCredentials.create(ACCESS_KEY, SECRET_KEY)));
        client.createBucket(request -> request.bucket(BUCKET));
        client.putBucketVersioning(request -> request.bucket(BUCKET)
                .versioningConfiguration(config -> config.status(BucketVersioningStatus.ENABLED)));
        store = new S3ReportBodyStore(client, BUCKET);
    }

    @AfterAll
    static void stop() {
        if (client != null) {
            client.close();
        }
        STORE.stop();
    }

    private static String newKey() {
        return "reports/v1/report/" + UUID.randomUUID() + ".md";
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void storesAndReadsBackTheSameBytesWithTypeAndHashMetadata() {
        String key = newKey();
        byte[] body = bytes("## 투자 목적\n한글 본문과 emoji 없는 Markdown.\n");
        String sha256 = ReportObjects.sha256(body);

        store.put(key, body, sha256);

        assertThat(store.get(key)).isEqualTo(body);
        HeadObjectResponse head = client.headObject(request -> request.bucket(BUCKET).key(key));
        assertThat(head.contentType()).startsWith("text/markdown");
        assertThat(head.metadata()).containsEntry("sha256", sha256);
    }

    @Test
    void theSameKeyCannotBeOverwritten() {
        String key = newKey();
        byte[] original = bytes("처음 본문");
        store.put(key, original, ReportObjects.sha256(original));
        byte[] other = bytes("덮어쓰려는 본문");

        assertThatThrownBy(() -> store.put(key, other, ReportObjects.sha256(other)))
                .isInstanceOf(ObjectAlreadyExistsException.class);

        assertThat(store.get(key)).isEqualTo(original);
    }

    @Test
    void deleteRemovesEveryVersionAndIsQuietForMissingKeys() {
        String key = newKey();
        byte[] body = bytes("지울 본문");
        store.put(key, body, ReportObjects.sha256(body));
        // 같은 접두사를 가진 다른 키는 건드리지 않는다.
        String sibling = key + ".bak";
        store.put(sibling, body, ReportObjects.sha256(body));

        store.delete(key);

        assertThatThrownBy(() -> store.get(key)).isInstanceOf(ObjectMissingException.class);
        assertThat(client.listObjectVersions(request -> request.bucket(BUCKET).prefix(key)).versions())
                .noneMatch(version -> version.key().equals(key));
        assertThat(client.listObjectVersions(request -> request.bucket(BUCKET).prefix(key)).deleteMarkers())
                .noneMatch(marker -> marker.key().equals(key));
        assertThat(store.get(sibling)).isEqualTo(body);
        // 없는 키를 지워도 오류가 아니다(정리 작업의 재시도).
        store.delete(key);
        store.delete(newKey());
    }

    @Test
    void missingObjectAndUnreachableStorageAreDifferentFailures() {
        assertThatThrownBy(() -> store.get(newKey())).isInstanceOf(ObjectMissingException.class);

        // 아무도 듣지 않는 포트: 일시 장애로 본다(호출자는 503).
        try (S3Client unreachable = ReportStorageConfiguration.build(
                "us-east-1", "http://127.0.0.1:1",
                StaticCredentialsProvider.create(AwsBasicCredentials.create(ACCESS_KEY, SECRET_KEY)))) {
            S3ReportBodyStore down = new S3ReportBodyStore(unreachable, BUCKET);
            byte[] body = bytes("본문");
            assertThatThrownBy(() -> down.put(newKey(), body, ReportObjects.sha256(body)))
                    .isInstanceOf(StorageUnavailableException.class);
            assertThatThrownBy(() -> down.get(newKey())).isInstanceOf(StorageUnavailableException.class);
            assertThatThrownBy(() -> down.delete(newKey())).isInstanceOf(StorageUnavailableException.class);
        }
    }

    @Test
    void wrongCredentialsAreReportedAsUnavailableNotAsMissing() {
        try (S3Client wrong = ReportStorageConfiguration.build(
                "us-east-1", "http://" + STORE.getHost() + ":" + STORE.getMappedPort(8333),
                StaticCredentialsProvider.create(AwsBasicCredentials.create("wrong-key", "wrong-secret")))) {
            S3ReportBodyStore denied = new S3ReportBodyStore(wrong, BUCKET);
            byte[] body = bytes("본문");
            assertThatThrownBy(() -> denied.put(newKey(), body, ReportObjects.sha256(body)))
                    .isInstanceOf(StorageUnavailableException.class);
        }
    }
}
