plugins {
    id("org.springframework.boot")
}

dependencies {
    implementation(project(":common"))
    implementation("org.springframework.boot:spring-boot-starter-batch-jdbc")

    testImplementation("org.springframework.boot:spring-boot-starter-batch-jdbc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation(testFixtures(project(":common")))
}

tasks.bootJar {
    archiveFileName.set("app.jar")
}

tasks.bootRun {
    jvmArgs("-Duser.timezone=UTC")
}
