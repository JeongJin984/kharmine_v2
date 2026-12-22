#!/usr/bin/env bash
# 로컬 개발 환경 준비: .env가 없을 때만 .env.example로 만들고 비밀값을 무작위로 채운다.
# 기존 .env는 절대 덮어쓰지 않는다. 생성한 값을 화면에 찍지 않는다.
set -euo pipefail

cd "$(dirname "$0")/.."

for tool in docker openssl; do
    if ! command -v "$tool" >/dev/null 2>&1; then
        echo "필요한 도구가 없습니다: $tool" >&2
        exit 1
    fi
done
if ! docker compose version >/dev/null 2>&1; then
    echo "docker compose(v2)가 필요합니다." >&2
    exit 1
fi

if [ -e .env ]; then
    echo ".env가 이미 있어 그대로 둡니다. 새로 만들려면 직접 지운 뒤 다시 실행하세요."
    exit 0
fi

umask 077
tmp="$(mktemp .env.tmp.XXXXXX)"
trap 'rm -f "$tmp"' EXIT

while IFS= read -r line || [ -n "$line" ]; do
    line="${line%$'\r'}"
    case "$line" in
        *=__GENERATE__)
            # 영숫자만 쓴다(SQL·URL·셸에서 따로 이스케이프할 필요가 없도록).
            printf '%s=%s\n' "${line%%=*}" "$(openssl rand -hex 24)" >>"$tmp"
            ;;
        *)
            printf '%s\n' "$line" >>"$tmp"
            ;;
    esac
done <.env.example

mv "$tmp" .env
trap - EXIT

echo ".env를 만들었습니다(비밀값은 무작위 생성). 다음 단계:"
echo "  docker compose --profile dev up --build"
