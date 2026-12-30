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
| `caddy:2.11.9-alpine` | 배포용 TLS 프록시(`docker/compose/deploy.tls.yaml`, ADR 0034). 2026-12-29 기준 정식 최신 2.11.9 |
| `mysql:9.7.4` | DB (테스트와 같은 태그) |
| `chrislusf/seaweedfs:4.59` | 로컬 S3 호환 저장소, ADR 0002 |

이미지는 태그로 고정했고 다이제스트 고정은 하지 않았다.

## M1에서 추가 (2026-12-22)

| 항목 | 버전 | 근거 |
|---|---|---|
| Bouncy Castle `bcprov-jdk18on` | 1.87 | Maven Central 최신 정식. Argon2id 구현(spring-security-crypto가 요구), Boot BOM 밖 |
| `spring-security-crypto`, `jackson-databind`(tools.jackson) | Boot BOM 4.2.1 | common에 추가. 버전은 BOM을 따른다. `spring-boot-starter-mail`은 메일 기능을 없애며 뺐다(ADR 0036) |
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

## M7에서 추가

| 항목 | 버전 | 근거 |
|---|---|---|
| `com.google.zxing:core` | 3.5.4 | MFA 등록용 QR 코드. 전이 의존성 없음. Maven Central의 최신은 3.6.0(2026-12-19)이지만 나온 지 9일이라 2025-11-11에 나온 3.5.4를 골랐다. OSV 기준 알려진 취약점 0건(2026-12-28) |

## M6에서 추가

| 항목 | 버전 | 근거 |
|---|---|---|
| `spring-boot-starter-micrometer-metrics` | Boot BOM 4.2.1 | ADR 0015-2 |
| `micrometer-registry-prometheus` | Boot BOM 4.2.1 (Micrometer 1.17.1) | ADR 0015-2. 관리 포트는 JDK 내장 `HttpServer`로 내므로 웹 서버 의존성을 늘리지 않는다 |

### 검사 도구 (앱에 들어가지 않음)

| 항목 | 버전 | 근거 |
|---|---|---|
| gitleaks (`ghcr.io/gitleaks/gitleaks`) | 8.30.1, 다이제스트 고정 | GitHub releases의 최신 정식(2026-12-22 확인). 네트워크를 끊고 돌린다 |
| osv-scanner (`ghcr.io/google/osv-scanner`) | 2.7.1, 다이제스트 고정 | GitHub releases 확인. 2.8.1은 확인 당일, 2.8.0은 5일 전에 나온 판이라 한 달 넘게 쓰인 2.7.1을 골랐다. 취약점 DB를 내려받아 비교하고 의존성 이름은 보내지 않는다 |

Trivy는 2026년 3월 배포물이 변조된 적이 있어(GHSA-69fq-xp46-6x23) 쓰지 않는다(ADR 0016-9).

### 취약점 검사 결과 (2026-12-22)

- **백엔드 런타임 의존성(전이 포함) core 155·admin 168·worker 133개, 프런트 lockfile 247개: 알려진 취약점 0건.** 검사기가 실제로 잡는지는 log4j-core 2.14.1(8건 발견)로 확인했다.
- **api 이미지의 OS 패키지(Ubuntu 26.04, `eclipse-temurin:21.0.13.1_2-jre`): 알려진 취약점이 있다.** krb5·perl(심각도 9.8 이상), expat·openssl·glibc 등 23개 패키지. DB에 배포판 수정본이 표시된 것은 없다. 베이스 이미지에 든 Go 1.27.3 도구에도 7건이 있고 1.27.4에서 고쳐졌다. 새 베이스 이미지가 나오면 올린다. admin·worker는 같은 베이스를 쓰지만 따로 검사하지 못했다.
- **web 이미지(nginx 1.30.9-alpine):** zlib 1건, busybox 18건이 있고 배포판 수정본이 있다. 1.30 계열의 최신 태그에도 들어 있지 않아 이미지를 만들 때 `apk upgrade`로 받는다.
- 라이선스 검토는 하지 않았다(GATE-12).
