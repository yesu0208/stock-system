#!/bin/bash
# 이미 운영 중인 MySQL(볼륨 있음)에 서비스별 계정을 만드는 1회용 스크립트 (여러 번 실행해도 안전)
#
# 순서:
#   1) .env 에 BFF_DB_USER/BFF_DB_PASSWORD, STOCK_DB_USER/STOCK_DB_PASSWORD, ACCOUNT_DB_USER/ACCOUNT_DB_PASSWORD 추가
#   2) 저장소 루트에서 실행:  ./deploy/mysql/create-service-users.sh
#   3) 서버 재시작:          docker compose up -d bff-server stock-server stock-server-b account-server
#   4) 모두 정상이면(선택) 공용 계정의 권한 회수:  ./deploy/mysql/create-service-users.sh --revoke-shared
# .env 에 MYSQL_EXPORTER_PASSWORD 가 있으면 모니터링용 읽기 전용 계정(exporter)도 만듦
#
# 비밀번호는 명령줄에 넣지 않음 (프로세스 목록에 남지 않게)
#   - 서비스 계정 비밀번호: SQL 과 함께 docker compose exec 의 표준 입력으로
#   - root 비밀번호: mysql 컨테이너가 이미 가진 MYSQL_ROOT_PASSWORD 를 컨테이너 안에서 읽음
set -euo pipefail

cd "$(dirname "$0")/../.."

env_value() {
  # .env 에서 KEY=VALUE 의 VALUE (따옴표 제거)
  local key="$1"
  grep -E "^${key}=" .env | tail -n 1 | cut -d= -f2- | sed -e 's/^"//' -e 's/"$//' -e "s/^'//" -e "s/'$//"
}

sql_quote() {
  printf "%s" "$1" | sed "s/'/''/g"
}

SHARED_USER="$(env_value DB_USER || true)"

sql=""
for pair in "bff_db:BFF" "stock_db:STOCK" "account_db:ACCOUNT"; do
  db="${pair%%:*}"
  prefix="${pair##*:}"
  user="$(env_value "${prefix}_DB_USER" || true)"
  password="$(env_value "${prefix}_DB_PASSWORD" || true)"
  if [ -z "$user" ] || [ -z "$password" ]; then
    echo "건너뜀: ${prefix}_DB_USER / ${prefix}_DB_PASSWORD 가 .env 에 없음 (${db} 는 공용 계정 유지)"
    continue
  fi
  if [ "${1:-}" = "--revoke-shared" ]; then
    if [ -n "$SHARED_USER" ] && [ "$SHARED_USER" != "$user" ]; then
      sql+="REVOKE ALL PRIVILEGES ON \`${db}\`.* FROM '$(sql_quote "$SHARED_USER")'@'%';"$'\n'
      echo "공용 계정(${SHARED_USER})의 ${db} 권한 회수"
    fi
    continue
  fi
  sql+="CREATE USER IF NOT EXISTS '$(sql_quote "$user")'@'%' IDENTIFIED BY '$(sql_quote "$password")';"$'\n'
  sql+="ALTER USER '$(sql_quote "$user")'@'%' IDENTIFIED BY '$(sql_quote "$password")';"$'\n'
  sql+="GRANT ALL PRIVILEGES ON \`${db}\`.* TO '$(sql_quote "$user")'@'%';"$'\n'
  echo "계정 준비: ${user} → ${db}"
done

# mysqld-exporter 계정 (서버 상태 조회만: 서비스 DB 의 데이터는 읽거나 바꾸지 못함)
#   PROCESS·REPLICATION CLIENT: 실행 중 쿼리·InnoDB·복제 상태, SELECT 는 performance_schema 만
EXPORTER_PW="$(env_value MYSQL_EXPORTER_PASSWORD || true)"
if [ "${1:-}" != "--revoke-shared" ] && [ -n "$EXPORTER_PW" ]; then
  sql+="CREATE USER IF NOT EXISTS 'exporter'@'%' IDENTIFIED BY '$(sql_quote "$EXPORTER_PW")' WITH MAX_USER_CONNECTIONS 3;"$'\n'
  sql+="ALTER USER 'exporter'@'%' IDENTIFIED BY '$(sql_quote "$EXPORTER_PW")';"$'\n'
  sql+="GRANT PROCESS, REPLICATION CLIENT ON *.* TO 'exporter'@'%';"$'\n'
  sql+="GRANT SELECT ON performance_schema.* TO 'exporter'@'%';"$'\n'
  echo "계정 준비: exporter (모니터링)"
fi

if [ -z "$sql" ]; then
  echo "실행할 작업이 없습니다"
  exit 0
fi
sql+="FLUSH PRIVILEGES;"

# 작은따옴표: $MYSQL_ROOT_PASSWORD 는 이 셸이 아니라 컨테이너 안에서 풀림
printf "%s\n" "$sql" | docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot'
echo "완료"
