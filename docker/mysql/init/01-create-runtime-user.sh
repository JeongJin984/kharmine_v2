#!/bin/sh
# 런타임 계정을 마이그레이션 계정과 따로 만든다 (DB 1장).
# - 런타임 계정: 여기서는 권한을 주지 않는다. migrate 작업이 마이그레이션 뒤에 테이블별로 준다
#   (audit_log는 SELECT·INSERT만, 나머지는 SELECT·INSERT·UPDATE·DELETE). DDL 권한은 없다.
# - 마이그레이션 계정: 위 권한을 줄 수 있도록 GRANT OPTION을 받는다.
# 빈 데이터 볼륨에서 처음 뜰 때 한 번만 실행된다.
set -eu

: "${KHARMINE_RUNTIME_USER:?}"
: "${KHARMINE_RUNTIME_PASSWORD:?}"
: "${MYSQL_USER:?}"

# 값은 dev-init.sh가 만든 영숫자뿐이지만, SQL에 끼워 넣기 전에 다시 확인한다.
for value in "$KHARMINE_RUNTIME_USER" "$KHARMINE_RUNTIME_PASSWORD" "$MYSQL_DATABASE" "$MYSQL_USER"; do
    case "$value" in
        *[!A-Za-z0-9_]*) echo "user names, runtime password and database must be alphanumeric" >&2; exit 1 ;;
    esac
done

MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=socket -uroot <<SQL
CREATE USER '${KHARMINE_RUNTIME_USER}'@'%' IDENTIFIED BY '${KHARMINE_RUNTIME_PASSWORD}';
GRANT ALL PRIVILEGES ON \`${MYSQL_DATABASE}\`.* TO '${MYSQL_USER}'@'%' WITH GRANT OPTION;
SQL
