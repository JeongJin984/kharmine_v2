plugins {
    id("org.springframework.boot")
}

dependencies {
    implementation(project(":common"))
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-session-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-actuator")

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

tasks.test {
    // 가장 오래 걸리는 모듈이라 테스트 JVM 2개로 나눈다. JVM마다 MySQL 컨테이너가 따로라 데이터가 섞이지 않는다.
    maxParallelForks = if (Runtime.getRuntime().availableProcessors() >= 8) 2 else 1
    // 계약 테스트의 입력. 문서만 바뀌어도 다시 돈다.
    inputs.files(rootProject.file("../docs/openapi.yaml"), rootProject.file("../spec/core/KHARMINE_REST_API.md"))
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
