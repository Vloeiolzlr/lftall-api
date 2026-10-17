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

## 6. `.env.prod` 채우기 (8-3 · 8-4 값이 모이면)
```bash
cp deploy/prod-env.example .env.prod
chmod 600 .env.prod
nano .env.prod          # 저장 Ctrl+O → Enter, 나가기 Ctrl+X
```
- `DB_PASSWORD` · `OAUTH_COOKIE_SECRET` · `ADMIN_TOTP_KEY` 는 각각 `openssl rand -base64 48` 값
- 깃에 안 올라감 (`.gitignore`). 서버에만 있음 → 잃어버리지 않게 비밀번호 관리자에도 보관

## 7. 켜기 · 확인
```bash
docker compose --env-file .env.prod -f compose.prod.yaml up -d --build
docker compose --env-file .env.prod -f compose.prod.yaml ps
curl https://api.lftall.com/actuator/health       # {"status":"UP"...}
```
로그: `docker compose --env-file .env.prod -f compose.prod.yaml logs -f app`

새 코드 반영 (main 에 머지된 뒤):
```bash
cd ~/lftall-api && git pull
docker compose --env-file .env.prod -f compose.prod.yaml up -d --build
```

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

## 9. 백업에서 되돌리기 (사고 때만)
```bash
cd ~/lftall-api
docker compose --env-file .env.prod -f compose.prod.yaml stop app
docker compose --env-file .env.prod -f compose.prod.yaml exec -T postgres \
  sh -c 'pg_restore -U "$POSTGRES_USER" -d lftall --clean --if-exists' < ~/lftall-backups/<파일이름>.dump
docker compose --env-file .env.prod -f compose.prod.yaml start app
```
