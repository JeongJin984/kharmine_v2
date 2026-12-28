#!/usr/bin/env bash
# 백업 복구 검증 (SPEC GATE-10, Runbook 16장). 떠 있는 로컬 스택의 DB를 백업해 임시 MySQL에 되살리고 원본과 비교한다.
#   ./scripts/backup/verify-restore.sh
# 원본은 읽기만 한다. 백업 파일과 임시 컨테이너는 끝나면 지운다(금융 기록이 디스크에 남지 않게).
# 쓰기가 없을 때 돌린다. 도는 중에 원본이 바뀌면 비교가 어긋나 실패로 나온다.
set -euo pipefail

cd "$(dirname "$0")/../.."
export MSYS_NO_PATHCONV=1

image="$(docker compose --profile dev config --images | grep '^mysql:')"
source_id="$(docker compose --profile dev ps -q mysql)"
if [ -z "$source_id" ]; then
    echo "mysql이 떠 있지 않습니다. ./scripts/run.sh up 뒤에 실행하세요." >&2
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
in_source 'mysqldump -uroot --single-transaction --quick --routines --triggers --set-gtid-purged=OFF kharmine' >"$work/dump.sql"
tail -c 200 "$work/dump.sql" | grep -q 'Dump completed' || { echo "FAIL 백업이 끝까지 쓰이지 않았습니다." >&2; exit 1; }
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
compare() {
    if cmp -s "$work/a" "$work/b"; then
        echo "ok   $1"
    else
        echo "FAIL $1 (원본과 복구본이 다릅니다)" >&2
        diff "$work/a" "$work/b" | cut -f1 | head -n 5 >&2 || true
        fail=1
    fi
}

echo "3/4 모든 테이블의 내용 비교"
in_source "mysql -uroot -N -e \"SELECT CONCAT('CHECKSUM TABLE \`', table_name, '\`;') FROM information_schema.tables WHERE table_schema='kharmine' AND table_type='BASE TABLE' ORDER BY table_name\"" >"$work/checks.sql"
in_source 'mysql -uroot -N kharmine' <"$work/checks.sql" >"$work/a"
in_target 'mysql -uroot -N kharmine' <"$work/checks.sql" >"$work/b"
compare "테이블 $(wc -l <"$work/checks.sql" | tr -d ' ')개의 체크섬"

echo "4/4 복구본만으로 업무 규칙 확인"
zero() {
    local bad
    bad="$(printf '%s' "$2" | in_target 'mysql -uroot -N kharmine')"
    if [ "$bad" = "0" ]; then echo "ok   $1"; else echo "FAIL $1 ($bad건)" >&2; fail=1; fi
}
zero "마이그레이션이 모두 성공 상태" "SELECT COUNT(*) FROM flyway_schema_history WHERE success = 0"
zero "거래의 현재 리비전이 모두 있음" "SELECT COUNT(*) FROM ledger_entry e LEFT JOIN ledger_entry_revision r ON r.id = e.current_revision_id WHERE e.current_revision_id IS NOT NULL AND r.id IS NULL"
zero "보유 캐시의 슬롯이 모두 있음" "SELECT COUNT(*) FROM holding_current h LEFT JOIN asset_slot s ON s.id = h.asset_slot_id WHERE s.id IS NULL"
zero "활성 배정이 슬롯당 하나 이하" "SELECT COUNT(*) FROM (SELECT asset_slot_id FROM allocation WHERE valid_to IS NULL GROUP BY asset_slot_id HAVING COUNT(*) > 1) x"

echo "백업 $((dumped - started))초, 복구 $((restored - restore_started))초, 크기 $(($(wc -c <"$work/dump.sql") / 1024)) KiB"
[ "$fail" = 0 ] && echo "복구 검증 통과" || exit 1
