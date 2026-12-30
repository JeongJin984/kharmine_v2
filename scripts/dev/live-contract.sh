#!/usr/bin/env bash
# 실제 시세 제공자(LS증권)와의 계약 테스트. .env의 LS_SEC_APP_KEY·LS_SEC_APP_SECRET을 쓴다(값은 출력하지 않는다).
# 시세·종목 목록·환율 조회만 한다. 외부 네트워크를 쓰므로 verify.sh와 CI에는 들어가지 않는다.
set -euo pipefail

cd "$(dirname "$0")/../.."
for name in LS_SEC_APP_KEY LS_SEC_APP_SECRET; do
    if ! grep -qE "^$name=.*[^[:space:]]" .env 2>/dev/null; then
        echo ".env의 $name 값이 비어 있습니다. 키를 넣고 다시 실행하세요." >&2
        exit 1
    fi
done
cd backend
./gradlew :common:liveContractTest
