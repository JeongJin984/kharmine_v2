#!/usr/bin/env bash
# 로컬 개발 데이터를 전부 지운다(MySQL·객체 저장소 볼륨). 운영에서는 쓸 수 없다.
set -euo pipefail

cd "$(dirname "$0")/../.."

if [ ! -f .env ]; then
    echo ".env가 없습니다. 지울 로컬 환경이 없습니다." >&2
    exit 1
fi
app_env="$(grep -E '^APP_ENV=' .env | tail -n 1 | cut -d= -f2-)"
if [ "$app_env" != "local" ]; then
    echo "APP_ENV=local일 때만 실행할 수 있습니다(현재: ${app_env:-없음})." >&2
    exit 1
fi

echo "Compose 프로젝트 'kharmine'의 컨테이너와 볼륨(MySQL 데이터, 객체 저장소)을 모두 지웁니다."
echo "되돌릴 수 없습니다. 계속하려면 kharmine 을 입력하세요."
read -r answer
if [ "$answer" != "kharmine" ]; then
    echo "취소했습니다. 아무것도 지우지 않았습니다."
    exit 1
fi

docker compose --profile dev down --volumes
echo "지웠습니다. 다시 시작: docker compose --profile dev up --build"
