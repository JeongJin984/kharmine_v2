plugins {
    // Java 21 툴체인이 로컬에 없으면 내려받는다 (docs/adr/0003).
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "kharmine"

// 모듈은 서비스별 5개만 둔다 (ARCH 6장). 더 쪼개지 않는다.
include("common", "core", "admin", "worker", "mcp")
