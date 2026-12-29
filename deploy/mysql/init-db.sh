#!/bin/bash
# MySQL 최초 기동 시 1회 실행 (볼륨이 비어 있을 때만)
# 서비스별 DB 를 만들고 권한을 부여함.
# 서비스별 계정 분리: {BFF,STOCK,ACCOUNT}_DB_USER / _PASSWORD 가 있으면 그 계정을 만들어 자기 DB 에만 권한
#   (한 서비스가 뚫려도 다른 서비스 DB 는 읽거나 바꿀 수 없게)
#   없으면 공용 앱 계정(MYSQL_USER)에 그 DB 권한 → .env 에 서비스별 계정을 넣지 않은 설치도 그대로 동작
# 이미 볼륨이 있는 설치는 이 스크립트가 다시 돌지 않으므로 deploy/mysql/create-service-users.sh 를 한 번 실행
set -e

# SQL 문자열 안의 작은따옴표 이스케이프
sql_quote() {
  printf "%s" "$1" | sed "s/'/''/g"
}

grant_db() {
  local db="$1" user="$2" password="$3"
  if [ -n "$user" ] && [ -n "$password" ]; then
    echo "CREATE USER IF NOT EXISTS '$(sql_quote "$user")'@'%' IDENTIFIED BY '$(sql_quote "$password")';"
    echo "GRANT ALL PRIVILEGES ON \`${db}\`.* TO '$(sql_quote "$user")'@'%';"
  else
    echo "GRANT ALL PRIVILEGES ON \`${db}\`.* TO '$(sql_quote "$MYSQL_USER")'@'%';"
  fi
}

{
  echo "CREATE DATABASE IF NOT EXISTS bff_db     CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
  echo "CREATE DATABASE IF NOT EXISTS stock_db   CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
  echo "CREATE DATABASE IF NOT EXISTS account_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
  grant_db bff_db     "${BFF_DB_USER:-}"     "${BFF_DB_PASSWORD:-}"
  grant_db stock_db   "${STOCK_DB_USER:-}"   "${STOCK_DB_PASSWORD:-}"
  grant_db account_db "${ACCOUNT_DB_USER:-}" "${ACCOUNT_DB_PASSWORD:-}"
  echo "FLUSH PRIVILEGES;"
} | mysql -uroot -p"$MYSQL_ROOT_PASSWORD"
