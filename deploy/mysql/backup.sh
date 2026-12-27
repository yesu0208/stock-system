#!/bin/bash
# [신규] MySQL 일일 백업: bff_db·stock_db·account_db → gzip
# 장 마감 배치(20:15 KST)가 끝난 뒤 실행. EC2 기본 시간대는 UTC 이므로 crontab 예 (20:40 KST = 11:40 UTC):
#   PATH=/usr/local/bin:/usr/bin:/bin
#   40 11 * * 1-5 /home/ubuntu/stock-system/deploy/mysql/backup.sh >> /home/ubuntu/backup.log 2>&1
# .env 에 BACKUP_S3_URI 가 있으면 S3 로도 복사
set -euo pipefail

APP_DIR="${APP_DIR:-$(cd "$(dirname "$0")/../.." && pwd)}"
BACKUP_DIR="${BACKUP_DIR:-$HOME/backups/mysql}"
KEEP_DAYS="${KEEP_DAYS:-7}"

cd "$APP_DIR"

# .env 에서 값 하나만 읽음 (CRLF 줄 끝·따옴표 제거)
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
trap 'rm -f "$file.tmp"' ERR

# 설정 파일의 "..." 안에서 깨지지 않게 \ 와 " 이스케이프
cnf_escape() {
  printf '%s' "$1" | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g'
}

# 비밀번호는 명령줄·환경변수에 남지 않게 stdin 으로 넘겨
# 컨테이너 안 권한 600 임시 설정 파일로만 사용하고 바로 삭제
# 3개 DB 를 한 번에 덤프해야 서비스 간 데이터가 같은 시점으로 맞음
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

# 압축이 정상일 때만 정식 이름으로 (깨진 백업이 남지 않게)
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
