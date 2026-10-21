#!/usr/bin/env bash
# 무중단 배포. 서버에서: cd ~/lftall-api && git pull && bash deploy/deploy.sh
# 1) main 받기 → 2) 새 이미지 빌드 (그동안 지금 앱이 계속 받음)
# 3) 새 이미지로 app-next 켜고 건강 확인 → 4) app 을 새 이미지로 다시 만들고 건강 확인 → 5) app-next 끄기
# 3 에서 새 앱이 안 켜지면 app-next 만 끄고 멈춤 → 지금 앱은 그대로 (이전 버전으로 계속 서비스)
set -euo pipefail
cd "$(dirname "$0")/.."

DC=(docker compose --env-file .env.prod -f compose.prod.yaml --profile deploy)

# Caddy 컨테이너 안에서 앱의 /actuator/health 가 UP 인지 (JRE 이미지엔 curl 이 없어서 Caddy 의 wget 사용)
wait_up() {
	for _ in $(seq 1 90); do
		if "${DC[@]}" exec -T caddy wget -qO- "http://$1:8080/actuator/health" 2>/dev/null | grep -q '"UP"'; then
			echo "✓ $1 켜짐"
			return 0
		fi
		sleep 2
	done
	echo "✗ $1 이 3분 안에 안 켜짐 — 로그: docker compose --env-file .env.prod -f compose.prod.yaml logs --tail 100 $1"
	return 1
}

echo "1/5 main 받기"
git pull --ff-only

echo "2/5 새 이미지 빌드 (지금 앱은 계속 받음)"
"${DC[@]}" build app

# Caddy 설정이 바뀌었으면 다시 읽기. compose 설정 자체가 바뀌었을 때만 Caddy 를 새로 만듦 (1초 미만)
"${DC[@]}" up -d --no-deps caddy
"${DC[@]}" exec -T caddy caddy reload --config /etc/caddy/Caddyfile

echo "3/5 새 앱(app-next) 켜기"
"${DC[@]}" up -d --no-deps --force-recreate app-next
if ! wait_up app-next; then
	"${DC[@]}" logs --tail 100 app-next || true
	"${DC[@]}" rm -sf app-next
	echo "배포 멈춤 — 지금 앱은 이전 버전 그대로입니다"
	exit 1
fi
sleep 3   # Caddy 가 app-next 를 살아 있다고 볼 때까지 (health_interval 2s)

echo "4/5 app 을 새 이미지로 다시 만들기 (그동안 app-next 가 받음)"
"${DC[@]}" up -d --no-deps --force-recreate app
wait_up app
sleep 3   # Caddy 가 app 을 다시 살아 있다고 볼 때까지

echo "5/5 app-next 끄기"
"${DC[@]}" rm -sf app-next
docker image prune -f >/dev/null
echo "배포 끝 ✓"
