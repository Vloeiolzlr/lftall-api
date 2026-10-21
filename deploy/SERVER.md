# 운영 서버 만들기 (8-2 · AWS Lightsail 서울)

한 대에 앱 · PostgreSQL 18 · PgBouncer · Caddy(HTTPS) 를 `compose.prod.yaml` 로 띄움.
값 채우기 · 첫 실행은 도메인(8-3) · 키(8-4) 가 준비된 뒤 8-6 에서.

## 1. 서버 만들기 (Lightsail 콘솔)
1. https://lightsail.aws.amazon.com → **Create instance**
2. Region: **Seoul (ap-northeast-2)**
3. Platform **Linux/Unix** → Blueprint **OS Only** → **Ubuntu 24.04 LTS**
4. **Enable automatic snapshots** 켜기 (매일 서버 통째 복사 · 최근 7개 보관 · 백업 2중)
5. Plan: **4 GB RAM · 2 vCPUs**
6. 이름 `lftall-api` → **Create instance**

## 2. 고정 IP · 방화벽
1. 인스턴스 → **Networking** → **Attach static IP** (서버를 다시 켜도 IP 가 안 바뀜. 이 IP 를 8-3 DNS 에 씀)
2. 같은 화면 **IPv4 Firewall** 을 아래 3개만 남김
   - SSH TCP 22
   - HTTP TCP 80 (인증서 받기 · https 로 넘기기)
   - HTTPS TCP 443
   - (선택) Custom UDP 443 — HTTP/3
3. DB(5432) · PgBouncer(6432) · 앱(8080) 은 열지 않음 (compose 가 밖으로 안 내보냄)

## 3. 접속
Lightsail 인스턴스 화면의 **Connect using SSH** (브라우저 창) 를 쓰면 됨.
PC Git Bash 로 하려면 **Account → SSH keys** 에서 서울 기본 키(.pem) 를 받고:
```bash
chmod 600 ~/Downloads/LightsailDefaultKey-ap-northeast-2.pem
ssh -i ~/Downloads/LightsailDefaultKey-ap-northeast-2.pem ubuntu@<고정IP>
```

## 4. Docker 설치 (서버에서, 한 번)
```bash
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker ubuntu
exit        # 다시 접속해야 docker 를 sudo 없이 씀
```
다시 접속 뒤 `docker compose version` 이 나오면 됨.

메모리 여유용 스왑 2GB (한 번):
```bash
sudo fallocate -l 2G /swapfile && sudo chmod 600 /swapfile && sudo mkswap /swapfile && sudo swapon /swapfile
echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
```

## 5. 코드 받기 (읽기 전용 배포 키)
```bash
ssh-keygen -t ed25519 -N "" -f ~/.ssh/id_ed25519
cat ~/.ssh/id_ed25519.pub
```
출력된 한 줄을 GitHub `lftall-api` → **Settings → Deploy keys → Add deploy key** 에 붙임 (Allow write access 는 끔).
```bash
git clone git@github.com:Vloeiolzlr/lftall-api.git
cd lftall-api
```

## 5-1. 도메인 · Cloudflare (8-3)
도메인 `lftall.com` 은 Cloudflare Registrar 에서 삼 (자동 갱신 켬, 등록 연락처 메일 `lftallcontact@gmail.com`).

**DNS** (`lftall.com` → DNS → Records)
| Type | Name | 값 | Proxy |
|---|---|---|---|
| A | `api` | Lightsail 고정 IP | **DNS only** (회색 구름 — Caddy 가 직접 인증서를 받음) |
| MX · TXT | `@` | Email Routing 이 자동으로 넣음 (잠김) | — |
| MX · TXT | `resend._domainkey` · 보내기용 하위 이름 | Resend Auto configure 가 넣음 (8-4, 5-2) | — |
| TXT | `_dmarc` | `v=DMARC1; p=none; adkim=r; aspf=r` (8-4) | — |

확인 (서버에서): `dig +short api.lftall.com` → 고정 IP

**R2** (R2 Object Storage)
- 버킷 `lftall-public` · `lftall-private` (Location hint APAC)
- `lftall-public` → Settings → Custom Domains → `files.lftall.com` (Active). `lftall-private` 는 공개 주소 없음
- 키: API Tokens → **Create Account API token** `lftall-api-server` · Object Read & Write · 두 버킷만 · Forever
  - Access Key ID → `STORAGE_ACCESS_KEY` · Secret Access Key → `STORAGE_SECRET_KEY` · Default 주소 → `STORAGE_ENDPOINT`
  - 한 번만 보여 줌 → 비밀번호 관리자에 보관, 채팅 · 깃에 붙이지 않기

**메일 받기** (Email Routing)
- `contact@lftall.com` → `lftallcontact@gmail.com` (Destination 인증 필요) · catch-all 은 그대로(버림)
- 보내기(`no-reply@`)는 8-4 Resend (5-2). Resend 의 SPF 는 보내기용 하위 이름에 따로 있어서 (메일 Return-Path `…@rsend.lftall.com`) 루트 SPF(`@`) 는 받기용 그대로 둠

**서버 `.env.prod` 에 R2 값** (6 의 `cp` · `chmod` 를 먼저)
```
STORAGE_ENDPOINT=https://<계정ID>.r2.cloudflarestorage.com
STORAGE_ACCESS_KEY=...
STORAGE_SECRET_KEY=...
STORAGE_PUBLIC_BASE_URL=https://files.lftall.com
```
키가 되는지 시험 (앱 없이, `~/lftall-api` 에서):
```bash
r2() { docker run --rm --env-file .env.prod --entrypoint sh amazon/aws-cli -c "export AWS_ACCESS_KEY_ID=\$STORAGE_ACCESS_KEY AWS_SECRET_ACCESS_KEY=\$STORAGE_SECRET_KEY AWS_DEFAULT_REGION=auto; $1"; }
r2 'echo hello-lftall > /tmp/t.txt && aws s3 cp /tmp/t.txt s3://lftall-public/test.txt --endpoint-url $STORAGE_ENDPOINT'
curl -s https://files.lftall.com/test.txt          # hello-lftall
r2 'aws s3 ls s3://lftall-private --endpoint-url $STORAGE_ENDPOINT && echo PRIVATE-OK'
r2 'aws s3 rm s3://lftall-public/test.txt --endpoint-url $STORAGE_ENDPOINT'
```

## 5-2. 운영 키 · 메일 보내기 (8-4)
값은 `.env.prod` 에만 넣고 채팅 · 깃에 붙이지 않기. 넣은 뒤 확인은 값 없이 이름만:
```bash
awk -F= '!/^#/ && NF && $2=="" {print $1, "비어 있음"}' .env.prod   # ADMIN_BOOTSTRAP_* 만 나오면 됨
```

**디스코드** (Developer Portal, 5-2 때 만든 앱 그대로 — 봇이 이미 공식 서버에 있음)
- OAuth2 → Redirects 에 추가 (localhost 는 그대로):
  `https://api.lftall.com/login/oauth2/code/discord` · `https://api.lftall.com/api/me/discord/callback` · `https://api.lftall.com/api/clans/discord/callback`
- `DISCORD_CLIENT_ID` · `DISCORD_CLIENT_SECRET` · `DISCORD_BOT_TOKEN` · `DISCORD_HOME_GUILD_ID` 는 PC `.env` 와 같은 값

**구글** (Google Cloud 콘솔, 기존 OAuth 클라이언트)
- 사용자 인증 정보 → 클라이언트 → 승인된 리디렉션 URI 에 `https://api.lftall.com/login/oauth2/code/google` 추가
- Google 인증 플랫폼 → 브랜딩: 앱 이름 `LFTALL` · 홈 `https://lftall.com` · `/privacy` · `/terms` · 승인된 도메인 `lftall.com` · **로고 없음** (넣으면 심사) → 대상: **앱 게시** (프로덕션 단계)
- `GOOGLE_CLIENT_ID` · `GOOGLE_CLIENT_SECRET` 은 PC `.env` 와 같은 값

**메일 보내기** (Resend, 무료 월 3,000통 · 하루 100통)
- Domains → `lftall.com` · Region Tokyo → Auto configure (Cloudflare) → Verified
- API Keys → `lftall-api-server` · Sending access · `lftall.com` 만
- Cloudflare DNS 에 `_dmarc` TXT `v=DMARC1; p=none; adkim=r; aspf=r` (없으면 Gmail 에서 DMARC FAIL). 안정되면 `p=quarantine`
```
MAIL_HOST=smtp.resend.com
MAIL_PORT=587
MAIL_USERNAME=resend
MAIL_PASSWORD=<Resend API 키>
MAIL_FROM=LFTALL <no-reply@lftall.com>
```
- Lightsail 은 25번 포트가 막혀 있음 → 587 사용

**비밀 키 3개** (서버에서 만들고 바로 넣음, 화면에 안 나옴 · 빈 줄만 채움)
```bash
sed -i "s|^OAUTH_COOKIE_SECRET=$|OAUTH_COOKIE_SECRET=$(openssl rand -base64 48)|" .env.prod
sed -i "s|^ADMIN_TOTP_KEY=$|ADMIN_TOTP_KEY=$(openssl rand -base64 48)|" .env.prod
sed -i "s|^DB_PASSWORD=$|DB_PASSWORD=$(openssl rand -hex 32)|" .env.prod
```
- `DB_PASSWORD` 는 hex (PgBouncer 연결에 특수문자 문제 없게). DB 볼륨이 처음 만들어질 때 값으로 굳으니, 7 의 `up` 뒤에는 바꾸지 않기
- `ADMIN_TOTP_KEY` 를 바꾸면 관리자 OTP 를 모두 다시 등록해야 함

**시험 메일** (앱 없이, `~/lftall-api` 에서)
```bash
P=$(grep '^MAIL_PASSWORD=' .env.prod | cut -d= -f2-)
printf 'From: LFTALL <no-reply@lftall.com>\r\nTo: contact@lftall.com\r\nSubject: LFTALL test mail\r\n\r\nResend SMTP test.\r\n' > /tmp/test-mail.txt
curl --ssl-reqd --url smtp://smtp.resend.com:587 --user "resend:$P" --mail-from no-reply@lftall.com --mail-rcpt contact@lftall.com --upload-file /tmp/test-mail.txt && echo 보냄
unset P; rm /tmp/test-mail.txt
```
Gmail 받은편지함(스팸 아님) · 원본 표시에서 SPF · DKIM PASS (`dkim=pass header.i=@lftall.com`). `_dmarc` 를 막 넣었으면 Gmail 이 30분쯤 "없음" 을 기억해서 DMARC 가 FAIL 로 보일 수 있음 → 나중에 다시 보면 PASS

## 6. `.env.prod` 채우기 (8-3 · 8-4 값이 모이면)
```bash
cp deploy/prod-env.example .env.prod   # 8-3 에서 이미 했으면 건너뜀 (덮어씀!)
chmod 600 .env.prod
nano .env.prod          # 저장 Ctrl+O → Enter, 나가기 Ctrl+X
```
- `DB_PASSWORD` · `OAUTH_COOKIE_SECRET` · `ADMIN_TOTP_KEY` 는 5-2 의 명령으로 만듦 (DB 는 hex)
- `WEB_PROXY_KEY` (8-6): `openssl rand -hex 32` → 같은 값을 Vercel 프로젝트 → Settings → Environment Variables 에도 `WEB_PROXY_KEY` 로 (NEXT_PUBLIC_ 붙이지 않음). 화면 서버가 /api 요청에 사용자 IP 와 이 키를 붙이고, 서버는 키가 맞을 때만 그 IP 를 로그인 · 관리자 처리 기록에 씀
- `ADMIN_BOOTSTRAP_*` (8-6): 첫 SUPER 관리자. 선수 · 구단 가입에 안 쓸 이메일 (운영은 `contact@lftall.com`). 첫 로그인 `https://lftall.com/admin/login` 에서 인증 앱으로 2단계 인증 등록
- 구글 키는 통째로 복사: `GOOGLE_CLIENT_ID` 는 `숫자-….apps.googleusercontent.com`, `GOOGLE_CLIENT_SECRET` 은 `GOCSPX-…` (8-6 에서 잘린 값 때문에 `invalid_client`). 값을 바꾼 뒤엔 `up -d --force-recreate app`
- 깃에 안 올라감 (`.gitignore`). 서버에만 있음 → 잃어버리지 않게 비밀번호 관리자에도 보관

## 7. 켜기 · 확인
```bash
docker compose --env-file .env.prod -f compose.prod.yaml up -d --build
docker compose --env-file .env.prod -f compose.prod.yaml ps
curl https://api.lftall.com/actuator/health       # {"status":"UP"...}
```
로그: `docker compose --env-file .env.prod -f compose.prod.yaml logs -f app`

새 코드 반영 (main 에 머지된 뒤) — **끊김 없이** (#94):
```bash
cd ~/lftall-api && git pull && bash deploy/deploy.sh
```
- 하는 일: 새 이미지 빌드 → 두 번째 앱(`app-next`)을 새 버전으로 켜고 `/actuator/health` UP 확인 → `app` 을 새 버전으로 다시 만들고 UP 확인 → `app-next` 끄기. Caddy(`deploy/caddy/Caddyfile`)는 살아 있는 쪽으로만 보냄
- 새 버전이 3분 안에 안 켜지면 `app-next` 만 끄고 멈춤 → 이전 버전이 계속 서비스. 로그 보고 고친 뒤 다시 실행 (이때 `up -d` 로 app 을 새로 만들지 말 것 — 안 켜지는 새 이미지로 바뀜)
- 배포하는 1~2분은 앱이 2개라 메모리를 1.5GB 더 씀 (스왑 2GB 로 버팀)
- 예약 작업은 ShedLock · `SKIP LOCKED` 라 두 앱이 같이 돌아도 알림 · DM 이 두 번 가지 않음
- **DB 를 바꾸는 Flyway 파일은 "추가만"**: 새 버전이 마이그레이션을 하는 동안 이전 버전 앱이 계속 같은 DB 를 씀. 칸 · 표 추가는 OK, 칸 이름 바꾸기 · 지우기 · NOT NULL 추가는 두 번에 나눠서 (먼저 새 칸 추가하고 배포 → 다음 배포에서 옛 칸 정리)
- 끊김 확인 (다른 SSH 창): `while true; do curl -s -o /dev/null -w "%{http_code}\n" https://api.lftall.com/actuator/health; sleep 1; done` → 배포 내내 200
- 처음 한 번은 Caddy 설정 폴더가 바뀌어서(`deploy/Caddyfile` → `deploy/caddy/`) Caddy 가 1초쯤 다시 켜짐

`.env.prod` 값만 바꿨으면: `docker compose --env-file .env.prod -f compose.prod.yaml up -d --force-recreate app`

첫 배포 확인 (8-6, 2026-10-17 통과): 관리자 로그인 · 2단계 인증 → 시크릿 창에서 이메일 가입 · 구글 · 디스코드 로그인 → 디스코드 DM · 메일 도착 → 프로필 사진 업로드 (`https://files.lftall.com/…`) → 관리자 화면 **관리자** 의 접속 IP 가 https://ifconfig.me 와 같은지

## 8. DB 매일 백업
`deploy/backup.sh` → `~/lftall-backups/lftall-YYYYMMDD-HHMM.dump`, 14일 보관.
```bash
bash deploy/backup.sh       # 손으로 한 번 해서 "백업 끝" 확인
crontab -e                  # 처음이면 편집기로 1 (nano) 선택
```
맨 아래에 한 줄 (매일 19:00 UTC = 한국 04:00):
```
0 19 * * * bash /home/ubuntu/lftall-api/deploy/backup.sh >> /home/ubuntu/backup.log 2>&1
```
다음 날 `tail ~/backup.log` 로 확인. 서버가 통째로 망가질 때는 1-4 의 Lightsail 자동 스냅샷으로 되돌림.

PC 로 내려받아 보관 (PC Git Bash):
```bash
scp -i ~/Downloads/LightsailDefaultKey-ap-northeast-2.pem "ubuntu@<고정IP>:lftall-backups/*.dump" .
```

## 9. 백업에서 되돌리기
### 시험 (운영 DB 는 그대로, 8-6 에서 통과)
```bash
cd ~/lftall-api
C="docker compose --env-file .env.prod -f compose.prod.yaml"
$C exec -T postgres sh -c 'createdb -U "$POSTGRES_USER" lftall_restore_test'
$C exec -T postgres sh -c 'pg_restore -U "$POSTGRES_USER" -d lftall_restore_test --no-owner' < ~/lftall-backups/<파일이름>.dump
$C exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d lftall -tAc "select count(*) from users"'
$C exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d lftall_restore_test -tAc "select count(*) from users"'
$C exec -T postgres sh -c 'dropdb -U "$POSTGRES_USER" lftall_restore_test'
```
두 숫자가 같으면 백업이 살아 있음

### 실제로 되돌리기 (사고 때만 — 백업 뒤에 생긴 데이터는 사라짐)
`pg_restore --clean` 은 나눠 담는 표(알림 · 처리 기록) 때문에 실패하므로, DB 를 지우고 새로 만든 뒤 넣음
```bash
cd ~/lftall-api
C="docker compose --env-file .env.prod -f compose.prod.yaml"
$C stop app pgbouncer
$C exec -T postgres sh -c 'dropdb -U "$POSTGRES_USER" --force lftall && createdb -U "$POSTGRES_USER" lftall'
$C exec -T postgres sh -c 'pg_restore -U "$POSTGRES_USER" -d lftall --no-owner' < ~/lftall-backups/<파일이름>.dump
$C start pgbouncer app
```
