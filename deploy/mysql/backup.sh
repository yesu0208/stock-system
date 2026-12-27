#!/bin/bash
# MySQL 일일 백업 (bff_db, stock_db, account_db)
#
# - 세 DB 를 한 번에 덤프해 gzip 으로 저장하고, KEEP_DAYS(기본 7)일이 지난 백업은 지운다.
# - .env 에 BACKUP_S3_URI 가 있으면 S3 로도 복사한다. (EC2 역할에 s3:PutObject 권한 필요)
# - 장 마감 배치(20:15 KST)가 끝난 뒤 실행한다. EC2 는 UTC 기준이므로 crontab 은 11:40(= 20:40 KST):
#     PATH=/usr/local/bin:/usr/bin:/bin
#     40 11 * * 1-5 /home/ubuntu/stock-system/deploy/mysql/backup.sh >> /home/ubuntu/backup.log 2>&1
set -euo pipefail

APP_DIR="${APP_DIR:-$(cd "$(dirname "$0")/../.." && pwd)}"
BACKUP_DIR="${BACKUP_DIR:-$HOME/backups/mysql}"
KEEP_DAYS="${KEEP_DAYS:-7}"

cd "$APP_DIR"

# .env 전체를 source 하지 않고 필요한 값만 읽는다. (CRLF 줄 끝과 앞뒤 따옴표 제거)
env_value() {
  grep -E "^$1=" .env | tail -n 1 | cut -d= -f2- | tr -d '\r' | sed -e 's/^"//' -e 's/"$//'
}
MYSQL_ROOT_PASSWORD="$(env_value MYSQL_ROOT_PASSWORD || true)"
BACKUP_S3_URI="$(env_value BACKUP_S3_URI || true)"

if [ -z "$MYSQL_ROOT_PASSWORD" ]; then
  echo "MYSQL_ROOT_PASSWORD 를 .env 에서 찾지 못했습니다" >&2
  exit 1
fi

mkdir -p "$BACKUP_DIR"
ts="$(date +%Y%m%d-%H%M)"
file="$BACKUP_DIR/stock-system-$ts.sql.gz"

# 중간에 실패하면 쓰다 만 임시 파일을 지운다.
trap 'rm -f "$file.tmp"' ERR

# MySQL 설정 파일의 "..." 안에 넣을 수 있게 \ 와 " 를 이스케이프한다.
cnf_escape() {
  printf '%s' "$1" | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g'
}

# 비밀번호는 명령줄(ps)이나 환경변수에 남지 않도록 stdin 으로 컨테이너에 넘기고,
# 컨테이너 안에서 권한 600 임시 설정 파일로 만들어 mysqldump 가 읽게 한 뒤 바로 지운다.
# 세 DB 를 하나의 --single-transaction 으로 덤프해 서비스 간 데이터가 같은 시점이 되게 한다.
printf '[client]\nuser=root\npassword="%s"\n' "$(cnf_escape "$MYSQL_ROOT_PASSWORD")" \
  | docker compose exec -T mysql sh -c '
      umask 077
      cnf="$(mktemp)"
      trap "rm -f \"$cnf\"" EXIT
      cat > "$cnf"
      mysqldump --defaults-extra-file="$cnf" \
        --single-transaction --quick \
        --routines --triggers --events \
        --set-gtid-purged=OFF \
        --databases bff_db stock_db account_db
    ' \
  | gzip > "$file.tmp"

# 압축 파일이 정상일 때만 정식 이름으로 바꾼다. (깨진 파일이 정상 백업처럼 남지 않게)
if ! gzip -t "$file.tmp"; then
  echo "백업 파일이 깨졌습니다: $file.tmp" >&2
  rm -f "$file.tmp"
  exit 1
fi
mv "$file.tmp" "$file"

if [ -n "$BACKUP_S3_URI" ]; then
  aws s3 cp "$file" "$BACKUP_S3_URI/" --only-show-errors
fi

find "$BACKUP_DIR" -name 'stock-system-*.sql.gz' -mtime +"$KEEP_DAYS" -delete

echo "[$(date '+%F %T')] backup ok: $file ($(du -h "$file" | cut -f1))"
