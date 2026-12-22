#!/bin/sh
# 런타임 계정을 마이그레이션 계정과 따로 만든다 (DB 1장). 런타임 계정은 DDL 권한이 없다.
# 빈 데이터 볼륨에서 처음 뜰 때 한 번만 실행된다.
set -eu

: "${KHARMINE_RUNTIME_USER:?}"
: "${KHARMINE_RUNTIME_PASSWORD:?}"

# 값은 dev-init.sh가 만든 영숫자뿐이지만, SQL에 끼워 넣기 전에 다시 확인한다.
for value in "$KHARMINE_RUNTIME_USER" "$KHARMINE_RUNTIME_PASSWORD" "$MYSQL_DATABASE"; do
    case "$value" in
        *[!A-Za-z0-9_]*) echo "runtime user, password and database must be alphanumeric" >&2; exit 1 ;;
    esac
done

MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=socket -uroot <<SQL
CREATE USER '${KHARMINE_RUNTIME_USER}'@'%' IDENTIFIED BY '${KHARMINE_RUNTIME_PASSWORD}';
GRANT SELECT, INSERT, UPDATE, DELETE ON \`${MYSQL_DATABASE}\`.* TO '${KHARMINE_RUNTIME_USER}'@'%';
SQL
