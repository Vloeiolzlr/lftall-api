#!/usr/bin/env bash
# DB 매일 백업 (8-2). 서버에서 crontab 으로 매일 실행 → 순서는 deploy/SERVER.md
# 손으로 한 번: bash deploy/backup.sh
# 결과: ~/lftall-backups/lftall-YYYYMMDD-HHMM.dump (pg_dump 압축 형식). 14일 지난 파일은 지움
set -euo pipefail
cd "$(dirname "$0")/.."                       # lftall-api 폴더 (compose.prod.yaml 있는 곳)
BACKUP_DIR="${BACKUP_DIR:-$HOME/lftall-backups}"
KEEP_DAYS="${KEEP_DAYS:-14}"

mkdir -p "$BACKUP_DIR"
file="$BACKUP_DIR/lftall-$(date -u +%Y%m%d-%H%M).dump"
# DB 컨테이너 안에서 pg_dump → 서버 파일로. 다 받은 뒤에 이름을 바꿔서 반쯤 된 파일이 안 남음
docker compose --env-file .env.prod -f compose.prod.yaml exec -T postgres \
	sh -c 'pg_dump -U "$POSTGRES_USER" -d lftall -Fc' > "$file.part"
mv "$file.part" "$file"
find "$BACKUP_DIR" -name 'lftall-*.dump' -mtime +"$KEEP_DAYS" -delete
echo "$(date -u +%FT%TZ) 백업 끝: $file ($(du -h "$file" | cut -f1))"
