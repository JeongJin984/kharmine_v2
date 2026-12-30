import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
    java
    id("org.springframework.boot") version "4.2.1" apply false
}

// Boot BOM이 관리하지 않는 의존성만 여기서 고정한다 (docs/dependencies.md).
extra["archunitVersion"] = "1.5.1"
extra["bouncyCastleVersion"] = "1.87"
extra["zxingVersion"] = "3.5.4"
extra["awsSdkVersion"] = "2.61.5"

allprojects {
    group = "com.kharmine"
    version = "0.1.0"

    repositories {
        mavenCentral()
    }
}

subprojects {
    apply(plugin = "java")

    extensions.configure<JavaPluginExtension> {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(21))
        }
    }

    dependencies {
        // Security·Batch·Session 등은 Boot BOM 버전을 그대로 따른다.
        "implementation"(platform(SpringBootPlugin.BOM_COORDINATES))
        "testImplementation"(platform(SpringBootPlugin.BOM_COORDINATES))
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.compilerArgs.addAll(listOf("-parameters", "-Xlint:all", "-Werror"))
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        // BATCH_* 시각이 JVM 기본 시간대로 저장되므로 테스트도 UTC로 돌린다 (DB 9.2).
        jvmArgs("-Duser.timezone=UTC")
        testLogging {
            events("failed", "skipped")
            showStandardStreams = false
        }
    }

    // 동적 버전·SNAPSHOT 금지 (ARCH 1장).
    configurations.configureEach {
        resolutionStrategy {
            failOnDynamicVersions()
            failOnChangingVersions()
        }
    }
}

// core·admin·worker·mcp는 common에만 의존한다 (ARCH 6장 모듈 규칙).
val verifyModuleDependencies = tasks.register("verifyModuleDependencies") {
    group = "verification"
    description = "앱 모듈이 common 외의 프로젝트 모듈에 의존하지 않는지 검사한다."
    val violations = provider {
        val result = mutableListOf<String>()
        subprojects.forEach { p ->
            p.configurations.forEach { c ->
                c.dependencies.withType<ProjectDependency>().forEach { d ->
                    val target = d.path
                    val allowed = (target == ":common" && p.path != ":common") || target == p.path
                    if (!allowed) result += "${p.path} -> $target (${c.name})"
                }
            }
        }
        result.distinct()
    }
    doLast {
        val found = violations.get()
        check(found.isEmpty()) { "허용되지 않는 모듈 의존: $found" }
    }
}

subprojects {
    tasks.named("check") { dependsOn(rootProject.tasks.named("verifyModuleDependencies")) }
}

// 취약점 검사(scripts/dev/scan.sh)의 입력. 앱이 싣는 런타임 의존성 전체(전이 포함)를 gradle.lockfile 형식으로 쓴다.
subprojects {
    val runtimeModules = configurations.named("runtimeClasspath").flatMap { classpath ->
        classpath.incoming.resolutionResult.rootComponent.map { root ->
            val seen = sortedSetOf<String>()
            val visited = mutableSetOf<Any>()
            fun visit(component: org.gradle.api.artifacts.result.ResolvedComponentResult) {
                if (!visited.add(component.id)) return
                (component.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier)
                    ?.let { seen += "${it.group}:${it.module}:${it.version}=runtimeClasspath" }
                component.dependencies.filterIsInstance<org.gradle.api.artifacts.result.ResolvedDependencyResult>()
                    .forEach { visit(it.selected) }
            }
            visit(root)
            seen.toList()
        }
    }
    val output = layout.buildDirectory.file("dependency-scan/gradle.lockfile")
    tasks.register("writeRuntimeDependencies") {
        group = "verification"
        description = "런타임 의존성 목록을 취약점 검사용 파일로 쓴다."
        inputs.property("modules", runtimeModules)
        outputs.file(output)
        doLast { output.get().asFile.writeText(runtimeModules.get().joinToString("\n", postfix = "\n")) }
    }
}
