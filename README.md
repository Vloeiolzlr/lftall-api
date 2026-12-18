<div align="center">

# LFT ALL — API 서버

**e스포츠 선수 · 구단 · 클랜을 잇는 매칭 플랫폼의 백엔드**

[![Live](https://img.shields.io/badge/Live-lftall.com-F2683C?style=flat-square)](https://lftall.com)
![Java](https://img.shields.io/badge/Java-25-ED8B00?style=flat-square&logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-4.1-6DB33F?style=flat-square&logo=springboot&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-18-4169E1?style=flat-square&logo=postgresql&logoColor=white)
![Gradle](https://img.shields.io/badge/Gradle-9-02303A?style=flat-square&logo=gradle&logoColor=white)
![Docker](https://img.shields.io/badge/Docker-Compose-2496ED?style=flat-square&logo=docker&logoColor=white)

[🌐 서비스 바로가기](https://lftall.com) · [🖥 프론트엔드 저장소 (lftall-web)](https://github.com/Vloeiolzlr/lftall-web) · [💬 디스코드](https://discord.gg/XUyst2y3MB)

</div>

<br>

![LFT ALL 홈](docs/images/home.png)

## 소개

**LFT ALL** 은 오버워치 2 · 발로란트 · 리그 오브 레전드 선수가 프로필을 올리고, 구단이 선수 모집 공고를 내고, 클랜끼리 클랜대전을 잡는 무료 매칭 서비스입니다.
이 저장소는 그 서비스의 **API 서버** 입니다. 2026년 10월부터 실제 서비스 중입니다.

| 숫자로 보기 | |
|---|---|
| API 주소 | 200개 이상 |
| 테스트 | 252개 (통합 70 · 단위 10 클래스) |
| DB 마이그레이션 | 52개 (Flyway) |
| 도메인 패키지 | 21개 |
| 머지한 PR | 110개 이상 |
| 공개 API 평균 응답 | 20ms 미만 (운영 서버 7일 기록) |

## 주요 기능

| 구분 | 기능 |
|---|---|
| 👤 선수 | 프로필 (게임 · 포지션 · 티어 · 하이라이트) · 공고 지원 · 지원 현황 |
| 🏢 구단 | 구단 인증 · 선수 모집 공고 (여러 포지션 · 지원 질문) · 지원자 관리 |
| 🛡 클랜 | 클랜 만들기 · 가입 신청 · 클랜원 모집 글 · 게임별 팀 |
| ⚔ 클랜대전 | 대전 신청 · 일정 변경 · 결과 · 분쟁 · 게임 + 서버별 랭킹 |
| 🏆 대회 | 대회 정보 게시판 · 회원 대회 공유 |
| 🔔 알림 | 사이트 알림 · 디스코드 봇 DM · 이메일 (회원 언어에 맞춰 한국어/영어) |
| 🌐 번역 | 선수 프로필 · 공고 · 구단 소개를 AI 로 영어 번역 (Claude API) |
| 🔐 계정 | 이메일 가입 (인증 코드) · 구글 · 디스코드 로그인 · 탈퇴 (30일 뒤 삭제) |
| 🧑‍💼 관리자 | 인증 심사 · 신고 처리 · 회원 · 공고 · 배너 · 공지 관리 · 2단계 인증 · 처리 기록 |

## 기술 스택

![LFT ALL 기술 스택](docs/images/stack.png)

## 아키텍처

![LFT ALL 서버 구조](docs/images/architecture.png)

## 기술 결정

- **DB 는 JdbcTemplate 로 SQL 직접 작성** — 화면 대부분이 필터 · 정렬 · 여러 테이블 조인이 들어간 목록이고, jsonb · 파티션 · `ON CONFLICT` 같은 PostgreSQL 기능을 많이 씁니다. 그래서 결과를 응답 모양 그대로 한 번에 읽는 SQL 이 더 단순했습니다. SQL 은 `*Repository` 에만 둡니다.
- **JWT 대신 DB 세션** — 쿠키에는 랜덤 토큰만, DB 에는 SHA-256 해시만 저장합니다. 로그아웃 · 정지 · 탈퇴 즉시 세션 줄을 지우면 끝나서, 토큰 만료를 기다릴 필요가 없습니다. 30일 슬라이딩 만료.
- **앱은 PgBouncer, Flyway 는 PostgreSQL 직접** — PgBouncer transaction 모드에서는 prepared statement · 잠금이 깨지므로 앱은 `prepareThreshold=0` 으로 PgBouncer 에, 마이그레이션은 5432 로 직접 붙습니다.
- **안 쓰는 업로드 자동 정리** — 사진을 올리고 저장하지 않으면 파일만 남습니다. 매일 새벽 작업이 어디에도 쓰이지 않는 파일을 지우고, 지원서 첨부 · 인증 서류 같은 비공개 파일은 기간이 지나면 지웁니다.
- **서버 한 대로 무중단 배포** — `deploy/deploy.sh` 가 새 이미지를 옆에 띄워 `/actuator/health` 가 UP 인지 확인한 뒤 교체합니다. 새 버전이 안 켜지면 지금 버전이 그대로 서비스합니다.
- **관리자 API 는 비관리자에게 404** — 관리자 주소가 있다는 것 자체를 숨기고, 관리자 처리 기록은 INSERT 만 합니다.
- **연락처는 서버에서 뺌** — 볼 권한이 없으면 이메일 · 디스코드 필드를 응답에서 아예 빼서, 화면에서 가리는 것에 기대지 않습니다.
- **알림은 도메인 이벤트로** — 서비스는 "지원했다" 같은 이벤트만 내고, 알림 쪽 리스너가 사이트 알림 · DM · 메일을 만듭니다. 같은 트랜잭션에서 처리해서 저장과 알림이 함께 성공하거나 함께 취소됩니다.
- **AI 번역은 한 번만** — 번역 결과를 DB 에 저장해 두고 원문이 바뀔 때만 다시 번역합니다. 한 달 비용 한도를 두고, 넘으면 원문을 그대로 보여 줍니다.
- **예약 작업은 ShedLock** — 정리 · 알림 · 통계 같은 예약 작업이 서버가 둘(무중단 교체 중)이어도 한 번만 돕니다.

## 테스트

통합 테스트는 **Testcontainers** 로 진짜 PostgreSQL 18 과 S3 호환 저장소를 띄워 실행합니다 (H2 같은 가짜 DB 를 쓰지 않음). 입력 검사 · 규칙 같은 로직은 **Mockito** 단위 테스트로 DB 없이 확인합니다.

파일 저장소 테스트용 컨테이너가 없어서 직접 만든 라이브러리를 씁니다.
➡ **[testcontainers-rustfs](https://github.com/Vloeiolzlr/testcontainers-rustfs)** — RustFS(S3 호환) 를 Testcontainers 로 띄우는 모듈

```bash
./gradlew test       # 전체 (Docker Desktop 이 켜져 있어야 함)
./gradlew unitTest   # 단위 테스트만 (Docker 없이)
```

## 리팩터링 · 테스트 개선 (2026.12)

기능을 다 만든 뒤 SOLID 기준으로 코드를 점검하고, 고칠 곳을 우선순위대로 정리해 리팩터링 PR 12개(#205 ~ #227)로 나눠 반영했습니다. 응답 모양과 DB 는 바꾸지 않았고, 매번 전체 테스트로 확인했습니다.

| 항목 | 전 | 후 |
|---|---|---|
| 전체 테스트 시간 (개발 PC) | 5분 29초 | **2분 44초 (-50%)** |
| 테스트 중 뜨는 컨테이너 | 최대 59개 | **3개** |
| 테스트 수 | 212개 | **252개** |
| 가장 큰 서비스 클래스 | 650줄 | **375줄** |

- **테스트 시간 반으로** — Spring 컨텍스트마다 PostgreSQL · RustFS 컨테이너를 새로 띄우던 것을, 컨테이너는 하나만 두고 컨텍스트마다 템플릿 DB 를 복제(`CREATE DATABASE ... TEMPLATE`)해 쓰도록 바꿨습니다. 테스트끼리 데이터는 섞이지 않습니다.
- **요청 본문 `Map` → DTO** — 선수 프로필 수정은 "안 보냄 / null / 값" 세 가지를 구분하는 `Patch<T>` 로 받습니다.
- **알림 큰 클래스 → 도메인 이벤트** — 21개 서비스가 의존하던 알림 클래스를 도메인별 이벤트 + 리스너로 나눴습니다.
- **글자로 된 상태 · 역할 → enum**, 복사된 도우미 코드 → 한 곳, 서비스 밖 SQL → `*Repository`, 큰 서비스 → 일 단위로 나누기.

운영 서버의 요청 기록(7일)을 보면 공개 API 평균 응답은 10 ~ 19ms 라서, 서버 성능 작업은 따로 하지 않았습니다.

## 로컬에서 실행

필요한 것: JDK 25 · Docker Desktop

```bash
git clone https://github.com/Vloeiolzlr/lftall-api.git
cd lftall-api
docker compose up -d     # PostgreSQL · PgBouncer · RustFS · Mailpit
./gradlew bootRun        # http://localhost:8080
```

| 로컬 주소 | 용도 |
|---|---|
| `localhost:8080` | API |
| `localhost:9001` | RustFS 콘솔 (파일 저장소) |
| `localhost:8025` | Mailpit (보낸 메일 확인) |

구글 · 디스코드 로그인, 디스코드 봇은 키가 없으면 꺼진 채로 켜집니다. 운영에 필요한 값은 [`deploy/prod-env.example`](deploy/prod-env.example) 에 이름만 적혀 있습니다.

## 프로젝트 구조

![LFT ALL API 프로젝트 구조](docs/images/structure.png)

## 만든 방식

이 프로젝트는 **AI 코딩 에이전트(Claude Code)** 와 함께 만들었습니다.

- **제가 한 것** — 서비스 기획 · 정책 결정 (권한 · 개인정보 · 데이터 보존 기간 등) · 이슈 작성 · 코드 리뷰 · 로컬 테스트 · PR 머지 · 서버 · 도메인 · 배포 구성 · 실제 운영 (장애 대응 · 사용자 문의 · 디스코드 커뮤니티)
- **Claude Code 가 한 것** — 코드 구현과 테스트 작성

작업은 [`CONTRIBUTING.md`](CONTRIBUTING.md) 의 흐름 (이슈 → 브랜치 → 커밋 → PR → Squash merge) 을 따랐고, 결정 기록은 [`PROGRESS.md`](PROGRESS.md) 에 남아 있습니다.

## 관련 저장소

- [lftall-web](https://github.com/Vloeiolzlr/lftall-web) — 프론트엔드 (Next.js 14 · TypeScript · Tailwind)
- [testcontainers-rustfs](https://github.com/Vloeiolzlr/testcontainers-rustfs) — 테스트용 RustFS 컨테이너 모듈

## 라이선스

Copyright (c) 2026 LFT ALL. All rights reserved.

이 저장소의 코드는 포트폴리오로 **보기 용도로만** 공개합니다. 저작권자의 사전 서면 허락 없이 사용 · 복사 · 수정 · 배포 · 판매할 수 없습니다. 자세한 내용은 [`LICENSE`](LICENSE) 를 보세요.

사용한 오픈소스 라이브러리는 각자의 라이선스를 따릅니다.
