#!/usr/bin/env bash
# 로컬 최초 관리자 계정을 만든다(이메일 확인 없이 바로 쓸 수 있고, 관리자 그룹에 들어간다).
# 값은 대화형으로만 받는다. 비밀번호는 명령줄 인수·로그·파일에 남기지 않는다.
# 같은 이메일의 계정이 이미 있으면 그 계정을 관리자 그룹에 넣기만 하고 비밀번호는 바꾸지 않는다.
# 로컬(APP_ENV=local)에서만 동작한다. 스택이 떠 있어야 한다(./scripts/dev/run.sh up).
set -euo pipefail

cd "$(dirname "$0")/../.."

if [ ! -f .env ]; then
    echo ".env가 없습니다. 먼저 ./scripts/dev/dev-init.sh 와 ./scripts/dev/run.sh up 을 실행하세요." >&2
    exit 1
fi
if [ ! -t 0 ]; then
    echo "터미널에서 직접 실행해 주세요(비밀번호를 대화형으로 받습니다)." >&2
    exit 1
fi

read -r -p "관리자 이메일: " BOOTSTRAP_ADMIN_EMAIL
read -r -p "이름(1~60자): " BOOTSTRAP_ADMIN_NICKNAME
read -r -s -p "비밀번호(12~128자): " BOOTSTRAP_ADMIN_PASSWORD
echo
read -r -s -p "비밀번호 확인: " password_again
echo
if [ "$BOOTSTRAP_ADMIN_PASSWORD" != "$password_again" ]; then
    echo "비밀번호가 서로 다릅니다. 아무것도 만들지 않았습니다." >&2
    exit 1
fi
unset password_again
export BOOTSTRAP_ADMIN_EMAIL BOOTSTRAP_ADMIN_NICKNAME BOOTSTRAP_ADMIN_PASSWORD

# -e NAME 형태로 넘겨 값이 명령줄에 나타나지 않게 한다.
if docker compose --profile dev run --rm --no-deps \
    -e SPRING_PROFILES_ACTIVE=bootstrap-admin \
    -e BOOTSTRAP_ADMIN_EMAIL -e BOOTSTRAP_ADMIN_NICKNAME -e BOOTSTRAP_ADMIN_PASSWORD \
    api >/dev/null 2>&1; then
    echo "관리자(운영자) 계정이 준비됐습니다. 관리자 페이지 전용 계정입니다. http://localhost:$(grep -E '^WEB_HOST_PORT=' .env | tail -n 1 | cut -d= -f2- | tr -d '\r')/admin/login 에서 로그인하세요."
else
    echo "만들지 못했습니다. 이메일 형식, 이름(1~60자), 비밀번호 길이(12~128자)를 확인하고," >&2
    echo "스택이 떠 있는지(./scripts/dev/run.sh status) 확인해 주세요." >&2
    exit 1
fi
