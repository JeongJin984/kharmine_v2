#!/usr/bin/env bash
# 로컬·CI 공통 검증 진입점 (ARCH 6장 CI 순서). Docker가 떠 있어야 한다(Testcontainers MySQL).
#   ./scripts/verify.sh            백엔드·프런트 검사와 테스트, 빌드
#   ./scripts/verify.sh --compose  위에 더해, 떠 있는 Compose 서비스 상태 확인
set -euo pipefail

cd "$(dirname "$0")/.."
root="$(pwd)"
check_compose=false
[ "${1:-}" = "--compose" ] && check_compose=true

step() { printf '\n== %s ==\n' "$1"; }

step "비밀값 검사: .env가 커밋 대상이 아닌지"
if git ls-files --error-unmatch .env >/dev/null 2>&1; then
    echo ".env가 git에 추적되고 있습니다." >&2
    exit 1
fi

step "프런트: 의존성 설치(lockfile 그대로)"
cd "$root/frontend"
npm ci

step "프런트: 타입 검사"
npm run typecheck

step "백엔드: 모듈 의존 규칙·단위·MySQL 통합 테스트"
cd "$root/backend"
./gradlew check

step "프런트: 컴포넌트·단위 테스트"
cd "$root/frontend"
npm test

step "빌드"
npm run build
cd "$root/backend"
./gradlew assemble

step "프런트: 의존성 취약점 점검"
cd "$root/frontend"
npm audit --audit-level=high

step "비밀값·의존성 취약점 검사"
"$root/scripts/scan.sh"

if $check_compose; then
    step "Compose 서비스 상태"
    cd "$root"
    # shellcheck disable=SC1091
    set -a; . ./.env; set +a
    fail=0
    probe() {
        local name="$1" url="$2" expected="$3" code
        code="$(curl -s -o /dev/null -w '%{http_code}' --max-time 10 "$url" || true)"
        if [ "$code" = "$expected" ]; then
            echo "ok   $name ($url -> $code)"
        else
            echo "FAIL $name ($url -> $code, 기대 $expected)"
            fail=1
        fi
    }
    probe "web"            "http://127.0.0.1:${WEB_HOST_PORT:-8088}/"                    200
    probe "api health"     "http://127.0.0.1:${API_HOST_PORT:-8080}/actuator/health"     200
    probe "api via web"    "http://127.0.0.1:${WEB_HOST_PORT:-8088}/api/v1/me"           401
    probe "admin health"   "http://127.0.0.1:${ADMIN_HOST_PORT:-8081}/actuator/health"   200
    probe "admin via web"  "http://127.0.0.1:${WEB_HOST_PORT:-8088}/admin"               302
    probe "admin login"    "http://127.0.0.1:${WEB_HOST_PORT:-8088}/admin/login"         200
    probe "mcp via web"    "http://127.0.0.1:${WEB_HOST_PORT:-8088}/mcp"                 401
    probe "mailpit"        "http://127.0.0.1:${MAILPIT_UI_HOST_PORT:-8025}/"             200
    probe "objectstore"    "http://127.0.0.1:${OBJECTSTORE_HOST_PORT:-8333}/"            403
    for svc in worker; do
        state="$(docker compose --profile dev ps --format '{{.State}}' "$svc" 2>/dev/null || true)"
        if [ "$state" = "running" ]; then echo "ok   $svc (running)"; else echo "FAIL $svc (state: ${state:-없음})"; fail=1; fi
    done
    migrate_exit="$(docker compose --profile dev ps -a --format '{{.ExitCode}}' migrate 2>/dev/null || true)"
    if [ "$migrate_exit" = "0" ]; then echo "ok   migrate (exit 0)"; else echo "FAIL migrate (exit: ${migrate_exit:-없음})"; fail=1; fi
    seed_exit="$(docker compose --profile dev ps -a --format '{{.ExitCode}}' seed 2>/dev/null || true)"
    if [ "$seed_exit" = "0" ]; then echo "ok   seed (exit 0)"; else echo "FAIL seed (exit: ${seed_exit:-없음})"; fail=1; fi
    [ "$fail" = 0 ] || exit 1
fi

if $check_compose; then
    step "브라우저 E2E (Playwright, 떠 있는 스택 대상)"
    cd "$root/frontend"
    npx playwright install chromium >/dev/null
    # Admin 흐름은 로컬 관리자(.env의 BOOTSTRAP_ADMIN_*)로 로그인한다. 없으면 그 테스트는 건너뛰므로 알린다.
    export E2E_ADMIN_EMAIL="${E2E_ADMIN_EMAIL:-${BOOTSTRAP_ADMIN_EMAIL:-}}"
    export E2E_ADMIN_PASSWORD="${E2E_ADMIN_PASSWORD:-${BOOTSTRAP_ADMIN_PASSWORD:-}}"
    if [ -z "$E2E_ADMIN_EMAIL" ] || [ -z "$E2E_ADMIN_PASSWORD" ]; then
        echo "주의: BOOTSTRAP_ADMIN_*가 비어 있어 Admin E2E는 미실행입니다." >&2
    fi
    npm run e2e
fi

printf '\n검증을 마쳤습니다.\n'
