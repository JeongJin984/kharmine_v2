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
    // Argon2id 구현 (spring-security-crypto가 요구). Boot BOM 밖이라 버전을 고정한다 (docs/dependencies.md).
    implementation("org.bouncycastle:bcprov-jdk18on:${rootProject.extra["bouncyCastleVersion"]}")
    runtimeOnly("org.flywaydb:flyway-mysql")
    runtimeOnly("com.mysql:mysql-connector-j")

    // security 패키지는 웹 앱(core·admin)만 쓴다. worker에는 서블릿·보안 의존성을 싣지 않는다.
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
