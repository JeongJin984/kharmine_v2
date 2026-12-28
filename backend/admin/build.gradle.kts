plugins {
    id("org.springframework.boot")
}

dependencies {
    implementation(project(":common"))
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-thymeleaf")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-session-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    // 실행 기록 화면이 단계별 결과를 JobRepository로 읽는다(admin ARCH 1장). admin은 Job을 정의·실행하지 않는다.
    implementation("org.springframework.boot:spring-boot-starter-batch-jdbc")

    // 2단계 인증 등록용 QR 코드. Boot BOM 밖이라 버전을 고정한다 (docs/dependencies.md).
    implementation("com.google.zxing:core:${rootProject.extra["zxingVersion"]}")

    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation(testFixtures(project(":common")))
}

tasks.bootJar {
    archiveFileName.set("app.jar")
}

tasks.bootRun {
    jvmArgs("-Duser.timezone=UTC")
}
