plugins {
    `java-library`
    `java-test-fixtures`
}

val bom = org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES

dependencies {
    api(platform(bom))
    api("org.springframework.boot:spring-boot-starter-data-jpa")
    api("org.springframework.boot:spring-boot-starter-flyway")
    api("org.springframework.boot:spring-boot-starter-validation")
    api("org.springframework.boot:spring-boot-starter-mail")
    api("org.springframework.security:spring-security-crypto")
    api("tools.jackson.core:jackson-databind")
    // 관찰 지표(ARCH 7장, ADR 0015). 버전은 Boot BOM.
    api("org.springframework.boot:spring-boot-starter-micrometer-metrics")
    implementation("io.micrometer:micrometer-registry-prometheus")
    // Argon2id 구현 (spring-security-crypto가 요구). Boot BOM 밖이라 버전을 고정한다 (docs/dependencies.md).
    implementation("org.bouncycastle:bcprov-jdk18on:${rootProject.extra["bouncyCastleVersion"]}")
    // 리포트 본문 저장(S3). Boot BOM 밖이라 AWS BOM으로 버전을 고정한다 (docs/dependencies.md).
    // HTTP 클라이언트는 JDK 것 하나만 싣는다(Apache·Netty 클라이언트 제외).
    implementation(platform("software.amazon.awssdk:bom:${rootProject.extra["awsSdkVersion"]}"))
    implementation("software.amazon.awssdk:s3") {
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
        exclude(group = "software.amazon.awssdk", module = "apache-client")
    }
    implementation("software.amazon.awssdk:url-connection-client")
    runtimeOnly("org.flywaydb:flyway-mysql")
    runtimeOnly("com.mysql:mysql-connector-j")

    // security 패키지는 웹 앱(core·admin·mcp)만 쓴다. worker에는 서블릿·보안 의존성을 싣지 않는다.
    compileOnly("org.springframework.boot:spring-boot-starter-security")
    compileOnly("org.springframework.boot:spring-boot-starter-webmvc")

    testFixturesApi(platform(bom))
    testFixturesApi("org.testcontainers:testcontainers-mysql")
    testFixturesApi("org.springframework:spring-test")
    testFixturesApi("org.springframework:spring-context")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc")
    testImplementation("com.tngtech.archunit:archunit-junit5:${rootProject.extra["archunitVersion"]}")
}

// 실제 제공자를 부르는 계약 테스트는 평소 검사에서 뺀다(TEST 6장). scripts/live-contract.sh로만 돌린다.
tasks.test {
    useJUnitPlatform { excludeTags("live") }
}
tasks.register<Test>("liveContractTest") {
    group = "verification"
    description = "운영자 키로 실제 시세 제공자와의 계약을 확인한다(외부 네트워크)."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("live") }
    systemProperty("kharmine.live.env-file", rootProject.file("../.env").absolutePath)
    outputs.upToDateWhen { false }
    testLogging { events("passed", "failed") }
}
