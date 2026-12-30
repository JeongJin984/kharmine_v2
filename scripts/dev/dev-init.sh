#!/usr/bin/env bash
# 로컬 개발 환경 준비: .env.example로 .env를 만들고 비밀값(__GENERATE__)을 무작위로 채운다.
# 이미 있는 .env의 값은 절대 바꾸지 않는다. .env.example에 새로 생긴 항목만 끝에 덧붙인다.
# 생성한 값을 화면에 찍지 않는다.
set -euo pipefail

cd "$(dirname "$0")/../.."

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

umask 077

# .env.example 한 줄을 .env에 쓸 줄로 바꾼다(비밀값 자리는 무작위 값으로).
materialize() {
    local line="$1"
    case "$line" in
        *=__GENERATE__)
            # 영숫자만 쓴다(SQL·URL·셸에서 따로 이스케이프할 필요가 없도록).
            printf '%s=%s\n' "${line%%=*}" "$(openssl rand -hex 24)"
            ;;
        *)
            printf '%s\n' "$line"
            ;;
    esac
}

if [ -e .env ]; then
    added=()
    while IFS= read -r line || [ -n "$line" ]; do
        line="${line%$'\r'}"
        case "$line" in
            ''|'#'*) continue ;;
        esac
        key="${line%%=*}"
        if ! grep -qE "^${key}=" .env; then
            if [ "${#added[@]}" -eq 0 ]; then
                printf '\n# --- dev-init.sh가 덧붙인 새 항목 ---\n' >>.env
            fi
            materialize "$line" >>.env
            added+=("$key")
        fi
    done <.env.example
    if [ "${#added[@]}" -eq 0 ]; then
        echo ".env가 이미 있고 빠진 항목이 없어 그대로 둡니다."
    else
        echo ".env의 기존 값은 그대로 두고 새 항목만 덧붙였습니다: ${added[*]}"
    fi
    exit 0
fi

tmp="$(mktemp .env.tmp.XXXXXX)"
trap 'rm -f "$tmp"' EXIT

while IFS= read -r line || [ -n "$line" ]; do
    line="${line%$'\r'}"
    materialize "$line" >>"$tmp"
done <.env.example

mv "$tmp" .env
trap - EXIT

echo ".env를 만들었습니다(비밀값은 무작위 생성). 다음 단계:"
echo "  ./scripts/dev/run.sh up --build"
