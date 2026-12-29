#!/usr/bin/env bash
# 로컬 스택(mysql, migrate, api, admin, worker, mcp, web, mailpit, objectstore)을 Docker Compose로 띄운다.
#   ./scripts/run.sh [up] [--build]   띄우고 준비될 때까지 기다린다(기본). --build면 이미지를 다시 만든다
#   ./scripts/run.sh down             멈추고 컨테이너를 지운다(데이터 볼륨은 남긴다)
#   ./scripts/run.sh status           서비스 상태
#   ./scripts/run.sh logs [서비스]    로그를 따라 본다(Ctrl+C로 종료)
# .env가 없으면 dev-init.sh로 먼저 만든다. 데이터까지 지우려면 reset-dev-data.sh를 쓴다.
set -euo pipefail

cd "$(dirname "$0")/.."

command="up"
build=false
service=""
for arg in "$@"; do
    case "$arg" in
        up|down|status|logs) command="$arg" ;;
        --build) build=true ;;
        -h|--help) sed -n '2,7p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
        -*) echo "알 수 없는 옵션: $arg (--build, --help)" >&2; exit 2 ;;
        *)
            if [ "$command" = "logs" ] && [ -z "$service" ]; then
                service="$arg"
            else
                echo "알 수 없는 명령: $arg (up, down, status, logs)" >&2
                exit 2
            fi
            ;;
    esac
done

if ! docker compose version >/dev/null 2>&1; then
    echo "docker compose(v2)가 필요합니다." >&2
    exit 1
fi
if ! docker info >/dev/null 2>&1; then
    echo "Docker가 실행 중이 아닙니다. Docker를 켠 뒤 다시 실행하세요." >&2
    exit 1
fi

if [ ! -f .env ]; then
    ./scripts/dev-init.sh >/dev/null
    echo ".env가 없어 새로 만들었습니다(비밀값 무작위 생성)."
else
    # 새 버전에서 늘어난 항목만 덧붙인다. 있는 값은 바꾸지 않는다.
    ./scripts/dev-init.sh | grep '덧붙였습니다' || true
fi

compose=(docker compose --profile dev)

env_value() {
    local value
    value="$(grep -E "^$1=" .env | tail -n 1 | cut -d= -f2- | tr -d '\r')"
    printf '%s' "${value:-$2}"
}

if [ "$command" = "up" ] && [ "$(env_value MARKET_DATA_PROVIDER MOCK)" = "LS_SEC" ] \
    && { [ -z "$(env_value LS_SEC_APP_KEY '')" ] || [ -z "$(env_value LS_SEC_APP_SECRET '')" ]; }; then
    echo "MARKET_DATA_PROVIDER=LS_SEC인데 .env의 LS_SEC_APP_KEY 또는 LS_SEC_APP_SECRET이 비어 있습니다." >&2
    exit 1
fi

# 시작이 실패하면 원인을 찾기 쉽게, 한 번 실행하고 끝나는 단계(migrate·seed)의 오류 줄을 보여 준다.
explain_failure() {
    local svc reason
    for svc in migrate seed; do
        if [ "$("${compose[@]}" ps -a --format '{{.ExitCode}}' "$svc" 2>/dev/null)" != "0" ]; then
            reason="$("${compose[@]}" logs --no-log-prefix "$svc" 2>/dev/null \
                | grep -E 'DomainException: |IllegalStateException: |Caused by: [A-Za-z.]+Exception: ' \
                | grep -vE '^\s+at ' | sed -E 's/^.*Exception: //' | awk '!seen[$0]++' | head -n 3)"
            echo >&2
            echo "'$svc' 단계가 실패해 시작하지 못했습니다." >&2
            if [ -n "$reason" ]; then
                printf '%s\n' "$reason" | sed 's/^/  원인: /' >&2
            fi
            if [ "$svc" = "seed" ]; then
                echo "  .env의 BOOTSTRAP_ADMIN_*(닉네임 2~20자, 비밀번호 12~128자, 셋 다 채우거나 셋 다 비움)와" >&2
                echo "  DEV_SEED_USER_PASSWORD(12자 이상)를 확인한 뒤 다시 실행하세요." >&2
            fi
            echo "  전체 로그: docker compose --profile dev logs $svc" >&2
            return
        fi
    done
}

case "$command" in
    up)
        args=(up --detach --wait)
        $build && args+=(--build)
        if ! "${compose[@]}" "${args[@]}"; then
            explain_failure
            exit 1
        fi
        echo
        echo "준비됐습니다."
        echo "  웹        http://localhost:$(env_value WEB_HOST_PORT 8088)"
        echo "  api 상태  http://localhost:$(env_value API_HOST_PORT 8080)/actuator/health"
        echo "  admin 상태 http://localhost:$(env_value ADMIN_HOST_PORT 8081)/actuator/health"
        echo "  메일함    http://localhost:$(env_value MAILPIT_UI_HOST_PORT 8025)"
        echo "멈추기: ./scripts/run.sh down"
        ;;
    down)
        "${compose[@]}" down
        echo "멈췄습니다. 데이터 볼륨은 남아 있습니다."
        ;;
    status)
        "${compose[@]}" ps --all
        ;;
    logs)
        if [ -n "$service" ]; then
            "${compose[@]}" logs --follow --tail 100 "$service"
        else
            "${compose[@]}" logs --follow --tail 100
        fi
        ;;
esac
