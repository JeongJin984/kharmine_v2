# 의존성 버전과 근거

확인일 2026-12-22. 버전은 기억이 아니라 아래 출처에서 확인했다. `latest`·`+`·SNAPSHOT은 쓰지 않으며, Gradle이 동적 버전을 만나면 빌드가 실패한다(`failOnDynamicVersions`).

## 빌드·런타임

| 항목 | 버전 | 근거 |
|---|---|---|
| Java | 21 (툴체인) | ARCH 1장, ADR 0003 |
| Gradle Wrapper | 9.9.4 (배포본 SHA-256 고정) | services.gradle.org/versions/current |
| foojay-resolver-convention | 1.0.0 | plugins.gradle.org |
| Spring Boot | 4.2.1 | Maven Central 최신 정식 4.2.x |
| MySQL | 9.7.4 (`mysql:9.7.4`) | Docker Hub 공식 이미지, ADR 0001 |
| ArchUnit | 1.5.1 | Maven Central (Boot BOM 밖) |

## Boot BOM 4.2.1이 관리하는 버전 (직접 지정하지 않음)

`spring-boot-dependencies-4.2.1.pom`에서 확인.

| 항목 | 버전 |
|---|---|
| Spring Framework | 7.1.1 |
| Spring Security | 7.2.1 |
| Spring Session | 4.2.0 |
| Spring Batch | 6.1.1 |
| Hibernate ORM | 7.4.18.Final |
| Flyway (`flyway-core`, `flyway-mysql`) | 12.11.0 |
| MySQL Connector/J | 26.10.0 |
| Jackson | 3.1.9 |
| Thymeleaf | 3.1.7.RELEASE |
| JUnit Jupiter | 6.1.3 |
| Testcontainers | 2.0.5 |

- Batch는 `spring-boot-starter-batch-jdbc`(JDBC JobRepository). 기본 `spring-boot-starter-batch`는 메타데이터를 저장하지 않는다.
- AWS SDK for Java 2.x는 M3에서 추가했다(아래 "M3에서 추가").

## 프런트 (`frontend/package.json`, 정확한 버전 고정 + `package-lock.json`)

| 항목 | 버전 |
|---|---|
| Node | 24.x (로컬 24.20.0, 이미지 `node:24.24.0-alpine`) |
| react / react-dom | 19.3.1 |
| react-router | 8.5.5 |
| @tanstack/react-query | 5.108.9 |
| vite | 8.4.5 |
| @vitejs/plugin-react | 6.3.1 |
| typescript | 7.1.2 |
| vitest | 5.1.2 |
| jsdom | 31.3.0 |
| @testing-library/react | 16.3.3 |
| @testing-library/jest-dom | 8.0.0 |

근거: npm 레지스트리의 각 패키지 최신 정식 버전(`npm view <pkg> version`).

## 컨테이너 이미지

| 이미지 | 용도 |
|---|---|
| `eclipse-temurin:21.0.13.1_2-jdk` / `-jre` | 백엔드 빌드 / 실행 |
| `node:24.24.0-alpine` | 프런트 빌드 |
| `nginx:1.30.9-alpine` | web 정적 파일 + 리버스 프록시 |
| `mysql:9.7.4` | DB (테스트와 같은 태그) |
| `axllent/mailpit:v1.35.1` | 로컬 메일 수신 |
| `chrislusf/seaweedfs:4.59` | 로컬 S3 호환 저장소, ADR 0002 |

이미지는 태그로 고정했고 다이제스트 고정은 하지 않았다.

## M1에서 추가 (2026-12-22)

| 항목 | 버전 | 근거 |
|---|---|---|
| Bouncy Castle `bcprov-jdk18on` | 1.87 | Maven Central 최신 정식. Argon2id 구현(spring-security-crypto가 요구), Boot BOM 밖 |
| `spring-security-crypto`, `spring-boot-starter-mail`, `jackson-databind`(tools.jackson) | Boot BOM 4.2.1 | common에 추가. 버전은 BOM을 따른다 |
| `@playwright/test` | 1.66.1 | npm 레지스트리 최신 정식. 브라우저 E2E |

## M3에서 추가 (2026-12-22)

| 항목 | 버전 | 근거 |
|---|---|---|
| AWS SDK for Java 2.x BOM (`software.amazon.awssdk:bom`) | 2.61.5 | Maven Central `maven-metadata.xml`의 release(2026-12-22 확인). 리포트 본문 저장(S3). Boot BOM 밖이라 `backend/build.gradle.kts`의 `awsSdkVersion`으로 고정 |
| `software.amazon.awssdk:s3`, `url-connection-client` | BOM 2.61.5 | common의 `integrations.storage`만 쓴다. HTTP 클라이언트는 JDK 것 하나만 싣고 `apache-client`·`netty-nio-client`는 제외했다 |
| `react-markdown` | 10.1.0 | npm 레지스트리 최신 정식. 원시 HTML을 해석하지 않는 Markdown 렌더러(ARCH 10장) |
| `remark-gfm` | 4.0.1 | npm 레지스트리 최신 정식. 표·취소선 등 GFM |
| `rehype-sanitize` | 6.0.0 | npm 레지스트리 최신 정식. 허용 목록 정화 |

`npm install` 결과 알려진 취약점 0건(2026-12-22). S3 호환 테스트 컨테이너는 Compose와 같은 `chrislusf/seaweedfs:4.59`를 쓴다(`S3ReportBodyStoreIT`).

## M5에서 추가 (2026-12-22)

| 모듈 | 항목 | 버전 | 근거 |
|---|---|---|---|
| admin | `spring-boot-starter-batch-jdbc` | Boot BOM 4.2.1 (Spring Batch 6.1.1) | 실행 기록 상세의 단계별 결과를 `JobRepository`로 읽는다(admin ARCH 1장, 직접 SQL 금지). worker와 같은 스타터. admin은 Job을 정의·실행하지 않고 `spring.batch.job.enabled=false`, `initialize-schema=never` |

새 외부 라이브러리는 없다. 관찰 지표 내보내기(Micrometer 레지스트리)는 추가하지 않았다(ADR 0014 13번, 확인 필요).

## M6에서 추가

| 항목 | 버전 | 근거 |
|---|---|---|
| `spring-boot-starter-micrometer-metrics` | Boot BOM 4.2.1 | ADR 0015-2 |
| `micrometer-registry-prometheus` | Boot BOM 4.2.1 (Micrometer 1.17.1) | ADR 0015-2. 관리 포트는 JDK 내장 `HttpServer`로 내므로 웹 서버 의존성을 늘리지 않는다 |
