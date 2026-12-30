#!/usr/bin/env bash
# 성능 측정과 EXPLAIN (ARCH 7장). 대표 데이터를 넣으므로 평소 개발 스택에는 쓰지 않는다.
# 격리 스택에서: COMPOSE_PROJECT_NAME=kharmine-perf ./scripts/dev/run.sh up --build  (포트는 .env에서 바꾼다)
#   COMPOSE_PROJECT_NAME=kharmine-perf ./scripts/dev/perf/run.sh seed      데이터 생성(한 번)
#   COMPOSE_PROJECT_NAME=kharmine-perf ./scripts/dev/perf/run.sh explain   실행 계획
#   COMPOSE_PROJECT_NAME=kharmine-perf ./scripts/dev/perf/run.sh load 45   부하(초)
set -euo pipefail
cd "$(dirname "$0")/../../.."
if [ -z "${COMPOSE_PROJECT_NAME:-}" ] || [ "$COMPOSE_PROJECT_NAME" = "kharmine" ]; then
    echo "COMPOSE_PROJECT_NAME에 개발 스택(kharmine)이 아닌 격리 스택 이름을 주세요." >&2
    exit 1
fi
set -a; . ./.env; set +a
if [ "${APP_ENV:-}" != "local" ]; then echo "APP_ENV=local에서만 실행합니다." >&2; exit 1; fi
if [ "${BOOTSTRAP_ADMIN_EMAIL:-}" != "ops@example.com" ]; then
    echo ".env의 BOOTSTRAP_ADMIN_EMAIL이 ops@example.com이어야 합니다(부하 사용자가 그 비밀번호 해시를 쓴다)." >&2
    exit 1
fi
case "${1:-}" in
    seed)
        docker compose --profile dev exec -T -e MYSQL_PWD="$DB_ROOT_PASSWORD" mysql \
            mysql -uroot --default-character-set=utf8mb4 kharmine < scripts/dev/perf/seed.sql
        ;;
    explain)
        docker compose --profile dev exec -T -e MYSQL_PWD="$DB_ROOT_PASSWORD" mysql \
            mysql -uroot --default-character-set=utf8mb4 -N -r kharmine < scripts/dev/perf/explain.sql
        ;;
    load)
        PERF_BASE_URL="http://localhost:${WEB_HOST_PORT:-8088}" PERF_PASSWORD="$BOOTSTRAP_ADMIN_PASSWORD" \
            node scripts/dev/perf/load.mjs "${2:-45}" "${3:-20}"
        ;;
    *) echo "사용법: $0 seed | explain | load [초] [동시 사용자]" >&2; exit 2 ;;
esac
