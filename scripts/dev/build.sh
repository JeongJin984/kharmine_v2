#!/usr/bin/env bash
# 배포 산출물을 만든다. 테스트는 돌리지 않는다(검증은 ./scripts/dev/verify.sh).
#   ./scripts/dev/build.sh            백엔드 실행 JAR 3개 + 프런트 정적 파일
#   ./scripts/dev/build.sh --images   위 대신 컨테이너 이미지(api·admin·worker·mcp·web)를 만든다
#   ./scripts/dev/build.sh --clean    이전 산출물을 지우고 새로 만든다(--images와 함께 쓸 수 있음)
set -euo pipefail

cd "$(dirname "$0")/../.."
root="$(pwd)"

images=false
clean=false
for arg in "$@"; do
    case "$arg" in
        --images) images=true ;;
        --clean) clean=true ;;
        -h|--help) sed -n '2,5p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
        *) echo "알 수 없는 옵션: $arg (--images, --clean, --help)" >&2; exit 2 ;;
    esac
done

step() { printf '\n== %s ==\n' "$1"; }

revision="$(git rev-parse --short HEAD 2>/dev/null || echo unknown)"
if [ -n "$(git status --porcelain 2>/dev/null)" ]; then
    revision="$revision-dirty"
fi

if $images; then
    command -v docker >/dev/null 2>&1 || { echo "docker가 필요합니다." >&2; exit 1; }
    step "컨테이너 이미지 (revision $revision)"
    build_args=()
    $clean && build_args+=(--no-cache)
    # 이미지 빌드는 .env 값을 쓰지 않는다. 없으면 자리만 채워 compose 파일 검증을 통과시킨다.
    export DB_URL="${DB_URL:-unused}" DB_USERNAME="${DB_USERNAME:-unused}" DB_PASSWORD="${DB_PASSWORD:-unused}" \
        DB_ROOT_PASSWORD="${DB_ROOT_PASSWORD:-unused}" DB_MIGRATION_USERNAME="${DB_MIGRATION_USERNAME:-unused}" \
        DB_MIGRATION_PASSWORD="${DB_MIGRATION_PASSWORD:-unused}" \
        OBJECTSTORE_ACCESS_KEY="${OBJECTSTORE_ACCESS_KEY:-unused}" OBJECTSTORE_SECRET_KEY="${OBJECTSTORE_SECRET_KEY:-unused}"
    docker compose --profile dev build "${build_args[@]}" api admin worker mcp web
    echo
    docker image ls --format '{{.Repository}}:{{.Tag}}  {{.Size}}' | grep -E '^kharmine-(api|admin|worker|mcp|web):' || true
    printf '\n이미지를 만들었습니다 (revision %s).\n' "$revision"
    exit 0
fi

step "백엔드 실행 JAR (revision $revision)"
cd "$root/backend"
gradle_tasks=(:core:bootJar :admin:bootJar :worker:bootJar :mcp:bootJar)
$clean && gradle_tasks=(clean "${gradle_tasks[@]}")
./gradlew "${gradle_tasks[@]}"

step "프런트 정적 파일"
cd "$root/frontend"
$clean && rm -rf dist
npm ci
npm run build

step "산출물"
cd "$root"
missing=0
for f in backend/core/build/libs/app.jar backend/admin/build/libs/app.jar backend/worker/build/libs/app.jar backend/mcp/build/libs/app.jar frontend/dist/index.html; do
    if [ -s "$f" ]; then
        printf '%8s  %s\n' "$(du -h "$f" | cut -f1)" "$f"
    else
        echo "없음: $f" >&2
        missing=1
    fi
done
[ "$missing" = 0 ] || exit 1
printf '\n빌드를 마쳤습니다 (revision %s). JAR은 -Duser.timezone=UTC로 실행합니다.\n' "$revision"
