#!/usr/bin/env bash
# 배포 파이프라인: 검증 → 이미지 빌드 → 배포. 단계는 docker/compose/ 의 compose 파일로 나뉘어 있다.
#   ./scripts/ops/deploy.sh [all]             검증 → 빌드 → 배포 (기본)
#   ./scripts/ops/deploy.sh verify            검증만 (ci.yaml). env 파일이 필요 없다
#   ./scripts/ops/deploy.sh build             이미지 빌드 (build.yaml). IMAGE_REGISTRY가 있으면 push까지
#   ./scripts/ops/deploy.sh release           이미 만든 이미지로 배포 (deploy.yaml). --tag 로 이전 리비전을 주면 되돌리기
#   ./scripts/ops/deploy.sh status            배포된 서비스 상태
#   ./scripts/ops/deploy.sh logs [서비스]     로그를 따라 본다(Ctrl+C로 종료)
#   ./scripts/ops/deploy.sh down              멈추고 컨테이너를 지운다(데이터 볼륨은 남긴다)
#   ./scripts/ops/deploy.sh bootstrap-admin   최초 관리자를 만들고 비밀번호 설정 링크를 한 번 보여 준다(관리자가 없을 때만)
# 옵션:
#   --env-file FILE   배포 값 파일 (기본 .env.deploy, 예시는 docker/compose/deploy.env.example)
#   --tag TAG         이미지 태그 (기본: git 리비전, 커밋하지 않은 변경이 있으면 -dirty)
#   --context NAME    배포 대상 Docker 컨텍스트 (기본: 지금 컨텍스트). 검증은 항상 이 컴퓨터에서 돈다
#   --with-infra      DB·저장소·데모 데이터도 함께 띄운다 (infra.yaml, APP_ENV=local|test 연습 전용)
#   --skip-verify     all 에서 검증을 건너뛴다 (운영에서는 쓸 수 없다)
# 비밀값은 화면에 찍지 않는다. 키는 env 파일에 값이 아니라 파일 위치(*_FILE)로 적는다.
set -euo pipefail

cd "$(dirname "$0")/../.."
compose_dir="docker/compose"

command="all"
env_file=".env.deploy"
tag=""
context=""
with_infra=false
skip_verify=false
service=""

usage() { sed -n '2,17p' "$0" | sed 's/^# \{0,1\}//'; }

while [ $# -gt 0 ]; do
    case "$1" in
        all|verify|build|release|status|logs|down|bootstrap-admin) command="$1" ;;
        --env-file|--tag|--context)
            [ $# -ge 2 ] || { echo "$1 뒤에 값이 필요합니다." >&2; exit 2; }
            case "$1" in
                --env-file) env_file="$2" ;;
                --tag) tag="$2" ;;
                --context) context="$2" ;;
            esac
            shift
            ;;
        --with-infra) with_infra=true ;;
        --skip-verify) skip_verify=true ;;
        -h|--help) usage; exit 0 ;;
        -*) echo "알 수 없는 옵션: $1 (--help)" >&2; exit 2 ;;
        *)
            if [ "$command" = "logs" ] && [ -z "$service" ]; then
                service="$1"
            else
                echo "알 수 없는 명령: $1 (all, verify, build, release, status, logs, down, bootstrap-admin)" >&2
                exit 2
            fi
            ;;
    esac
    shift
done

step() { printf '\n== %s ==\n' "$1"; }

if ! docker compose version >/dev/null 2>&1; then
    echo "docker compose(v2)가 필요합니다." >&2
    exit 1
fi
if ! docker info >/dev/null 2>&1; then
    echo "Docker가 실행 중이 아닙니다. Docker를 켠 뒤 다시 실행하세요." >&2
    exit 1
fi

# ---------- 1단계: 검증 ----------
# 순서는 ARCH 6장의 CI 순서다. 하나라도 실패하면 멈춘다.
ci_stages=(checkout frontend-types backend-check frontend-test frontend-build backend-build dependency-scan secrets-scan)

run_verify() {
    local stage
    for stage in "${ci_stages[@]}"; do
        step "검증: $stage"
        if ! docker compose -f "$compose_dir/ci.yaml" run --rm "$stage"; then
            echo >&2
            echo "검증 단계 '$stage'가 실패했습니다. 배포하지 않습니다." >&2
            exit 1
        fi
    done
    printf '\n검증을 마쳤습니다.\n'
}

if [ "$command" = "verify" ]; then
    run_verify
    exit 0
fi

# ---------- 배포 값 ----------
if [ ! -f "$env_file" ]; then
    echo "배포 값 파일이 없습니다: $env_file" >&2
    echo "  $compose_dir/deploy.env.example 을 복사해 채운 뒤 --env-file 로 주세요." >&2
    exit 1
fi
if git ls-files --error-unmatch "$env_file" >/dev/null 2>&1; then
    echo "배포 값 파일이 git에 추적되고 있습니다: $env_file" >&2
    exit 1
fi

env_value() {
    local value
    value="$(grep -E "^$1=" "$env_file" | tail -n 1 | cut -d= -f2- | tr -d '\r' || true)"
    printf '%s' "${value:-$2}"
}

app_env="$(env_value APP_ENV '')"
registry="$(env_value IMAGE_REGISTRY '')"
provider="$(env_value MARKET_DATA_PROVIDER '')"
tls_site="$(env_value TLS_SITE_ADDRESS '')"
storage_credentials="$(env_value REPORT_STORAGE_CREDENTIALS_FILE '')"
mysql_bundled="$(env_value MYSQL_BUNDLED '')"

case "$app_env" in
    local|test|stage|prod) ;;
    *) echo "$env_file 의 APP_ENV가 local, test, stage, prod 중 하나여야 합니다." >&2; exit 1 ;;
esac
if { [ "$app_env" = "prod" ] || [ "$app_env" = "stage" ]; } && $with_infra; then
    echo "--with-infra 는 연습 전용입니다(APP_ENV=local|test). APP_ENV=$app_env 에서는 쓸 수 없습니다." >&2
    exit 1
fi
if [ "$app_env" = "prod" ] && $skip_verify && [ "$command" = "all" ]; then
    echo "운영 배포는 검증을 건너뛸 수 없습니다. 되돌리기는 release --tag <이전 태그> 를 쓰세요." >&2
    exit 1
fi

if [ -z "$tag" ]; then
    tag="$(git rev-parse --short HEAD 2>/dev/null || true)"
    if [ -z "$tag" ]; then
        echo "git 리비전을 알 수 없습니다. --tag 로 이미지 태그를 주세요." >&2
        exit 1
    fi
    if [ -n "$(git status --porcelain 2>/dev/null)" ]; then
        if [ "$app_env" = "prod" ] && { [ "$command" = "all" ] || [ "$command" = "build" ]; }; then
            echo "커밋하지 않은 변경이 있습니다. 운영 이미지는 커밋된 리비전으로만 만듭니다." >&2
            exit 1
        fi
        tag="$tag-dirty"
    fi
fi
export IMAGE_TAG="$tag"

target=(docker)
[ -n "$context" ] && target=(docker --context "$context")

release_files=(-f "$compose_dir/deploy.yaml")
[ "$provider" = "LS_SEC" ] && release_files+=(-f "$compose_dir/deploy.market-data.yaml")
# MYSQL_BUNDLED=true면 MySQL을 같은 Compose 안에 띄운다. 옵션이 아니라 env 파일로 정한다
# (옵션을 빠뜨린 채 배포해 DB 컨테이너가 지워지는 일이 없게). 연습(--with-infra)에서는 항상 띄운다.
if [ "$mysql_bundled" = "true" ] || $with_infra; then
    release_files+=(-f "$compose_dir/deploy.mysql.yaml")
fi
# REPORT_STORAGE_CREDENTIALS_FILE이 있으면 S3 자격 증명 파일을 api·worker에 연결한다(AWS 밖의 서버).
[ -n "$storage_credentials" ] && release_files+=(-f "$compose_dir/deploy.report-storage.yaml")
# TLS_SITE_ADDRESS가 있으면 web 앞에 TLS 프록시를 둔다.
[ -n "$tls_site" ] && release_files+=(-f "$compose_dir/deploy.tls.yaml")
$with_infra && release_files+=(-f "$compose_dir/infra.yaml")
release=("${target[@]}" compose --env-file "$env_file" "${release_files[@]}")

# ---------- 2단계: 이미지 빌드 ----------
run_build() {
    step "이미지 빌드 (tag $IMAGE_TAG)"
    if [ -n "$registry" ]; then
        # 레지스트리가 있으면 이 컴퓨터에서 만들어 올리고, 배포 대상이 받아 간다.
        docker compose --env-file "$env_file" -f "$compose_dir/build.yaml" build
        step "이미지 올리기 ($registry)"
        docker compose --env-file "$env_file" -f "$compose_dir/build.yaml" push
    else
        # 레지스트리가 없으면 배포 대상 Docker에서 바로 만든다.
        "${target[@]}" compose --env-file "$env_file" -f "$compose_dir/build.yaml" build
    fi
}

# ---------- 3단계: 배포 ----------
# 시작이 막혔을 때 원인을 찾기 쉽게, 시작 검사(readiness guard)와 한 번 실행하고 끝나는 단계의 오류 줄을 보여 준다.
explain_failure() {
    local reason
    reason="$("${release[@]}" logs --no-log-prefix 2>/dev/null \
        | grep -E 'Startup blocked by the readiness guard: |DomainException: |IllegalStateException: ' \
        | grep -vE '^\s+at ' | sed -E 's/^.*Exception: //; s/^.*(Startup blocked)/\1/' | awk '!seen[$0]++' | head -n 5 || true)"
    echo >&2
    echo "배포하지 못했습니다 (tag $IMAGE_TAG)." >&2
    if [ -n "$reason" ]; then
        printf '%s\n' "$reason" | sed 's/^/  원인: /' >&2
    fi
    echo "  전체 로그: ./scripts/ops/deploy.sh logs --env-file $env_file" >&2
}

run_release() {
    local previous
    # 같은 태그로 다시 만든 이미지는 이름 없이 해시로만 남는다. 그때는 되돌릴 태그가 없다.
    previous="$("${release[@]}" ps --format '{{.Image}}' api 2>/dev/null | head -n 1 | grep -v '^sha256:' | sed 's/^.*://' || true)"
    step "배포 (APP_ENV $app_env, tag $IMAGE_TAG)"
    if [ -n "$registry" ]; then
        "${release[@]}" pull --quiet
    fi
    # migrate가 끝난 뒤 api·admin·worker·mcp, 그 뒤 web이 뜬다. 준비될 때까지 기다린다.
    if ! "${release[@]}" up --detach --wait --wait-timeout 600 --no-build --remove-orphans; then
        explain_failure
        exit 1
    fi
    echo
    "${release[@]}" ps --all --format 'table {{.Service}}\t{{.Image}}\t{{.Status}}'
    echo
    echo "배포했습니다 (tag $IMAGE_TAG)."
    echo "  주소  $(env_value APP_PUBLIC_ORIGIN '')"
    if [ -n "$previous" ] && [ "$previous" != "$IMAGE_TAG" ]; then
        echo "  되돌리기: ./scripts/ops/deploy.sh release --env-file $env_file --tag $previous"
        echo "  (DB 마이그레이션은 되돌리지 않습니다. 이전 리비전이 새 스키마에서 도는지 먼저 확인하세요.)"
    fi
}

case "$command" in
    all)
        if $skip_verify; then
            echo "주의: 검증을 건너뜁니다(미실행)." >&2
        else
            run_verify
        fi
        run_build
        run_release
        ;;
    build)
        run_build
        printf '\n이미지를 만들었습니다 (tag %s).\n' "$IMAGE_TAG"
        ;;
    release)
        run_release
        ;;
    status)
        "${release[@]}" ps --all
        ;;
    logs)
        if [ -n "$service" ]; then
            "${release[@]}" logs --follow --tail 100 "$service"
        else
            "${release[@]}" logs --follow --tail 100
        fi
        ;;
    down)
        "${release[@]}" down
        echo "멈췄습니다. 데이터 볼륨은 남아 있습니다."
        ;;
    bootstrap-admin)
        # 첫 운영자 계정은 여기서 만든다 (ADR 0036·0039). 관리자 페이지 전용 계정이고 서비스 회원 계정과 별개다.
        # 비밀번호는 받지 않는다.
        # 배포된 스택이 떠 있어야 한다(DB). 권한을 관리할 수 있는 활성 관리자가 이미 있으면 거부된다.
        read -r -p "관리자 이메일: " FIRST_OPERATOR_EMAIL
        read -r -p "이름(1~60자): " FIRST_OPERATOR_NICKNAME
        export FIRST_OPERATOR_EMAIL FIRST_OPERATOR_NICKNAME
        # -e NAME 형태로 넘겨 값이 명령줄에 나타나지 않게 한다. 출력은 화면에 그대로 흘리지 않고 링크 줄만 고른다.
        output="$("${release[@]}" run --rm --no-deps -T \
            -e SPRING_PROFILES_ACTIVE=first-operator -e FIRST_OPERATOR_EMAIL -e FIRST_OPERATOR_NICKNAME \
            api 2>&1 || true)"
        link="$(printf '%s\n' "$output" | tr -d '\r' | sed -n 's/^PASSWORD_LINK //p' | tail -n 1)"
        if [ -z "$link" ]; then
            echo >&2
            echo "최초 관리자를 만들지 못했습니다." >&2
            printf '%s\n' "$output" \
                | grep -E 'Startup blocked by the readiness guard: |DomainException: |IllegalStateException: ' \
                | grep -vE '^\s+at ' | sed -E 's/^.*Exception: //; s/^.*(Startup blocked)/\1/' | awk '!seen[$0]++' | head -n 3 \
                | sed 's/^/  원인: /' >&2 || true
            echo "  스택이 떠 있는지(status), 이메일 형식과 이름(1~60자)을 확인하세요." >&2
            echo "  관리자가 이미 있으면 운영자 계정은 어드민 화면(권한 › 운영자)에서 만듭니다." >&2
            exit 1
        fi
        unset output
        echo
        echo "관리자(운영자) 계정을 만들었습니다. 이 계정은 관리자 페이지 전용입니다. 아래 링크에서 비밀번호를 정한 뒤 $(env_value APP_PUBLIC_ORIGIN '')/admin/login 에서 로그인하세요."
        echo "링크는 24시간 동안 한 번만 쓸 수 있고, 지금만 보입니다. 잃어버렸으면 같은 이메일로 이 명령을 다시 실행하세요."
        echo
        echo "  $link"
        ;;
esac
