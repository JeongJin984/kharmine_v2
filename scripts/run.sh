#!/usr/bin/env bash
# 로컬 스택(mysql, migrate, api, admin, worker, web, mailpit, objectstore)을 Docker Compose로 띄운다.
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
fi

compose=(docker compose --profile dev)

env_value() {
    local value
    value="$(grep -E "^$1=" .env | tail -n 1 | cut -d= -f2- | tr -d '\r')"
    printf '%s' "${value:-$2}"
}

case "$command" in
    up)
        args=(up --detach --wait)
        $build && args+=(--build)
        "${compose[@]}" "${args[@]}"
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
