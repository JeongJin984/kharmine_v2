# ADR 0003: JDK 21은 Gradle 툴체인으로 자동 준비

- **ID:** ADR-0003 (2026-12-22)
- **배경:** 백엔드는 Java 21이다. 개발 PC에는 다른 버전(예: 26)만 깔려 있을 수 있다.
- **대안:** (a) 개발자가 JDK 21을 직접 설치 (b) Gradle Java Toolchain + foojay resolver로 없으면 자동 다운로드.
- **선택:** (b). `settings.gradle.kts`에 `org.gradle.toolchains.foojay-resolver-convention` 1.0.0, 모든 모듈 `JavaLanguageVersion.of(21)`. Gradle 자체는 설치된 JDK(17 이상)로 돌고, 컴파일·테스트는 21로 한다. Docker 빌드는 `eclipse-temurin:21` 이미지를 써서 다운로드가 없다.
- **영향:** 첫 빌드 때 JDK 21을 내려받는다(네트워크 필요).
- **되돌리기:** JDK 21을 직접 설치하면 자동 다운로드는 일어나지 않는다. 플러그인을 빼도 빌드는 같다.
- **관련 요구사항:** ARCH 1장, M0.
