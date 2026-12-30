#!/usr/bin/env bash
# 비밀값·의존성 취약점 검사. Docker가 필요하다. 이미지는 다이제스트로 고정한다(docs/dependencies.md).
#   ./scripts/dev/scan.sh
# 의존성 이름은 밖으로 보내지 않는다. 공개 취약점 DB를 내려받아(볼륨 kharmine-osv-db) 이 컴퓨터에서 비교한다.
set -euo pipefail
cd "$(dirname "$0")/../.."
# Git Bash가 컨테이너 안 경로를 Windows 경로로 바꾸지 않게 한다.
export MSYS_NO_PATHCONV=1
root="$(pwd -W 2>/dev/null || pwd)"
GITLEAKS="ghcr.io/gitleaks/gitleaks:v8.30.1@sha256:c00b6bd0aeb3071cbcb79009cb16a60dd9e0a7c60e2be9ab65d25e6bc8abbb7f"
OSV="ghcr.io/google/osv-scanner:v2.7.1@sha256:a70ffffc2bfd33482953e5d6b64c6fcdb30239717a07b0f0d3ab2859ce3e4cde"

echo "-- 비밀값: git 이력 전체"
docker run --rm --network none -v "$root:/repo:ro" "$GITLEAKS" git /repo --no-banner --redact --no-color -v

echo "-- 비밀값: 아직 커밋하지 않은 변경"
pending="$(git diff HEAD; git ls-files --others --exclude-standard | while IFS= read -r file; do cat -- "$file"; done)"
printf '%s' "$pending" | docker run --rm -i --network none "$GITLEAKS" stdin --no-banner --redact --no-color -v

echo "-- 의존성: 백엔드 런타임(전이 포함)과 프런트 lockfile"
(cd backend && ./gradlew -q writeRuntimeDependencies)
docker run --rm -v "$root:/repo:ro" -v kharmine-osv-db:/root/.cache "$OSV" scan source \
    --offline-vulnerabilities --download-offline-databases \
    -L gradle.lockfile:/repo/backend/core/build/dependency-scan/gradle.lockfile \
    -L gradle.lockfile:/repo/backend/admin/build/dependency-scan/gradle.lockfile \
    -L gradle.lockfile:/repo/backend/worker/build/dependency-scan/gradle.lockfile \
    -L gradle.lockfile:/repo/backend/mcp/build/dependency-scan/gradle.lockfile \
    -L /repo/frontend/package-lock.json
