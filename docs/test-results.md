# 테스트 실행 결과

## 2026-12-22 M0

환경: Windows 11, Docker 29.7.2, 호스트 JDK 26.0.2(Gradle 실행) + 툴체인 JDK 21(컴파일·테스트), Node 24.20.0.

### 실행한 명령

```bash
./scripts/dev-init.sh
docker compose --profile dev up --build -d --wait
./scripts/verify.sh --compose      # 종료 코드 0
```

`verify.sh`가 실행한 것: `npm ci`, `npm run typecheck`, `./gradlew check`, `npm test`, `npm run build`, `./gradlew assemble`, `npm audit --audit-level=high`, Compose 서비스 확인.

### 통과

| 대상 | 테스트 | 건수 |
|---|---|---:|
| common 단위 | `DecimalPolicyTest` | 5 |
| common 구조 | `ArchitectureTest` (ArchUnit) | 6 |
| common 통합(MySQL 9.7.4) | `EmptyDatabaseMigrationIT` | 1 |
| core 통합(MySQL 9.7.4) | `ApiBoundaryIT` | 5 |
| core 통합(MySQL 9.7.4) | `MigrateProfileIT` | 1 |
| admin 통합(MySQL 9.7.4) | `AdminBoundaryIT` | 3 |
| worker 통합(MySQL 9.7.4) | `BatchJdbcJobRepositoryIT` | 1 |
| frontend | `client.test.ts`, `App.test.tsx` | 6 |

백엔드 22건, 프런트 6건. 실패·건너뜀 0. `npm audit`: 취약점 0.

Compose 확인(9개 모두 ok): web 200, api health 200, web 경유 `/api/v1/me` 401(JSON 봉투), admin health 200, web 경유 `/admin` 401, mailpit 200, objectstore 익명 403, worker running, migrate 종료 코드 0.

수동 확인: 런타임 DB 계정 권한은 `SELECT, INSERT, UPDATE, DELETE`뿐이고 `CREATE TABLE`은 거부됨. `flyway_schema_history`에 0001~0004 성공. CSRF 토큰 없는 POST는 403 `CSRF_INVALID`. SeaweedFS 4.59 조건부 쓰기·체크섬·버전 관리(ADR 0002).

### 실패

없음. 진행 중 한 번 실패했다가 고친 것: Compose `migrate`가 웹 없는 모드에서 `HttpSecurity` 빈이 없어 시작 실패 → 보안 설정을 서블릿 웹 조건부로 바꾸고 `MigrateProfileIT`를 추가.

### 미실행

| 항목 | 이유 |
|---|---|
| 인수 테스트 AT-xx | M0에는 필수 AT가 없다(TEST 7장) |
| Playwright E2E | 대상 화면이 없다. M1부터 |
| 직전 스키마 버전에서 업그레이드 | 이전 버전이 없다. M1부터 |
| OpenAPI 계약 테스트 | 업무 엔드포인트가 없다 |
| AWS SDK for Java로 S3 호환 서버 호출 | 리포트 저장 코드가 없다. M3 |
| `scripts/reset-dev-data.sh` | 데이터를 지우는 스크립트라 실행하지 않음(문법 검사만) |
| `scripts/dev-init.sh`의 CRLF 체크아웃 경로 | LF 파일로만 실행함 |
| 호스팅 CI | CI 플랫폼 미정 |
| 포맷·정적 검사 단계 | 도구 미정. 컴파일 경고는 `-Xlint:all -Werror`로 실패 처리 |
