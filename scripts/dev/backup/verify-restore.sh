#!/usr/bin/env bash
# 백업 복구 검증 (SPEC GATE-10, Runbook 16장). 떠 있는 로컬 스택의 DB를 백업해 임시 MySQL에 되살리고 원본과 비교한다.
#   ./scripts/dev/backup/verify-restore.sh
# 원본은 읽기만 한다. 백업 파일과 임시 컨테이너는 끝나면 지운다(금융 기록이 디스크에 남지 않게).
# 복구본을 다시 덤프해 백업 파일과 한 글자까지 비교하므로, 도는 중에 원본이 바뀌어도 된다.
set -euo pipefail

cd "$(dirname "$0")/../../.."
export MSYS_NO_PATHCONV=1

image="$(docker compose --profile dev config --images | grep '^mysql:')"
source_id="$(docker compose --profile dev ps -q mysql)"
if [ -z "$source_id" ]; then
    echo "mysql이 떠 있지 않습니다. ./scripts/dev/run.sh up 뒤에 실행하세요." >&2
    exit 1
fi

target="kharmine-restore-check-$$"
work="$(mktemp -d)"
chmod 700 "$work"
cleanup() {
    docker rm -f -v "$target" >/dev/null 2>&1 || true
    rm -rf "$work"
}
trap cleanup EXIT

in_source() { docker exec -i "$source_id" sh -c "MYSQL_PWD=\"\$MYSQL_ROOT_PASSWORD\" $1"; }
in_target() { docker exec -i "$target" sh -c "MYSQL_PWD=\"\$MYSQL_ROOT_PASSWORD\" $1"; }

started=$SECONDS
echo "1/4 백업"
dump='mysqldump -uroot --single-transaction --quick --routines --triggers --set-gtid-purged=OFF --skip-comments --order-by-primary kharmine'
in_source "$dump" >"$work/dump.sql"
dumped=$SECONDS

echo "2/4 임시 MySQL에 복구"
MYSQL_ROOT_PASSWORD="$(openssl rand -hex 24)" docker run -d --name "$target" --network none \
    -e MYSQL_ROOT_PASSWORD -e MYSQL_DATABASE=kharmine "$image" \
    --character-set-server=utf8mb4 --collation-server=utf8mb4_0900_ai_ci --default-time-zone=+00:00 >/dev/null
for _ in $(seq 1 90); do
    # 초기화용 임시 서버는 TCP를 열지 않는다. TCP로 응답하면 준비된 것이다.
    in_target 'mysqladmin ping --protocol=tcp -h127.0.0.1 -uroot --silent' >/dev/null 2>&1 && ready=1 && break
    sleep 1
done
[ "${ready:-}" = 1 ] || { echo "FAIL 임시 MySQL이 뜨지 않았습니다." >&2; exit 1; }
restore_started=$SECONDS
in_target 'mysql -uroot kharmine' <"$work/dump.sql"
restored=$SECONDS

fail=0
echo "3/4 복구본을 다시 덤프해 백업과 비교"
in_target "$dump" >"$work/again.sql"
tables="$(grep -c '^CREATE TABLE' "$work/dump.sql")"
if [ "$tables" -gt 0 ] && cmp -s "$work/dump.sql" "$work/again.sql"; then
    echo "ok   테이블 $tables개의 구조와 내용이 모두 같음"
else
    echo "FAIL 복구본이 백업과 다릅니다(테이블 $tables개)." >&2
    fail=1
fi

echo "4/4 복구본만으로 업무 규칙 확인"
zero() {
    local bad
    bad="$(printf '%s' "$2" | in_target 'mysql -uroot -N kharmine')"
    if [ "$bad" = "0" ]; then echo "ok   $1"; else echo "FAIL $1 ($bad건)" >&2; fail=1; fi
}
zero "마이그레이션이 모두 성공 상태" "SELECT COUNT(*) FROM flyway_schema_history WHERE success = 0"
zero "거래의 현재 리비전이 모두 있음" "SELECT COUNT(*) FROM ledger_entry e LEFT JOIN ledger_entry_revision r ON r.id = e.current_revision_id WHERE e.current_revision_id IS NOT NULL AND r.id IS NULL"
zero "보유 캐시의 슬롯이 모두 있음" "SELECT COUNT(*) FROM holding_current h LEFT JOIN asset_slot s ON s.id = h.asset_slot_id WHERE s.id IS NULL"
zero "활성 배정이 슬롯당 하나 이하" "SELECT COUNT(*) FROM (SELECT asset_slot_id FROM portfolio_allocation WHERE valid_to IS NULL GROUP BY asset_slot_id HAVING COUNT(*) > 1) x"

echo "백업 $((dumped - started))초, 복구 $((restored - restore_started))초, 크기 $(($(wc -c <"$work/dump.sql") / 1024)) KiB"
[ "$fail" = 0 ] && echo "복구 검증 통과" || exit 1
