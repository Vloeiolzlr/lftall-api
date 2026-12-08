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
| 테스트 클래스 | 59개 (실제 PostgreSQL 로 실행) |
| DB 마이그레이션 | 42개 (Flyway) |
| 도메인 패키지 | 18개 |

## 주요 기능

| 구분 | 기능 |
|---|---|
| 👤 선수 | 프로필 (게임 · 포지션 · 티어 · 하이라이트) · 공고 지원 · 지원 현황 |
| 🏢 구단 | 구단 인증 · 선수 모집 공고 (여러 포지션 · 지원 질문) · 지원자 관리 |
| 🛡 클랜 | 클랜 만들기 · 가입 신청 · 클랜원 모집 글 · 게임별 팀 |
| ⚔ 클랜대전 | 대전 신청 · 일정 변경 · 결과 · 분쟁 · 게임 + 서버별 랭킹 |
| 🏆 대회 | 대회 정보 게시판 · 회원 대회 공유 |
| 🔔 알림 | 사이트 알림 · 디스코드 봇 DM · 이메일 (회원 언어에 맞춰 한국어/영어) |
| 🔐 계정 | 이메일 가입 (인증 코드) · 구글 · 디스코드 로그인 · 탈퇴 (30일 뒤 삭제) |
| 🧑‍💼 관리자 | 인증 심사 · 신고 처리 · 회원 · 공고 · 배너 · 공지 관리 · 2단계 인증 · 처리 기록 |

## 기술 스택

| 영역 | 사용 |
|---|---|
| 언어 · 프레임워크 | Java 25 · Spring Boot 4.1 · Spring Security 7 · Spring Data JPA (Hibernate 7) |
| DB | PostgreSQL 18 (`uuidv7()` 기본 키) · PgBouncer (transaction 모드) · HikariCP · Flyway |
| 파일 | S3 호환 저장소 — 로컬 RustFS · 운영 Cloudflare R2 (AWS SDK v2) |
| 인증 | DB 세션 + httpOnly 쿠키 · OAuth2 (Google · Discord) · 관리자 TOTP |
| 외부 연동 | Discord REST API (봇 DM · 채널 알림) · Resend (메일) |
| 빌드 · 테스트 | Gradle 9 (Kotlin DSL) · JUnit 5 · Testcontainers |
| 운영 | Docker Compose · Caddy (HTTPS) · AWS Lightsail (서울) · Cloudflare |

## 아키텍처

```mermaid
flowchart LR
    U[사용자 브라우저] --> CF[Cloudflare<br/>DNS]
    CF --> V[Vercel<br/>Next.js 프론트]
    V -- /api 프록시 --> C
    subgraph L[AWS Lightsail 서울]
        C[Caddy<br/>HTTPS] --> A[Spring Boot<br/>API]
        A --> P[PgBouncer]
        P --> DB[(PostgreSQL 18)]
        A -. Flyway 마이그레이션 .-> DB
    end
    A --> R2[(Cloudflare R2<br/>파일)]
    A --> M[Resend<br/>메일]
    A --> D[Discord<br/>봇 DM · 채널]
```

## 기술 결정

- **JWT 대신 DB 세션** — 쿠키에는 랜덤 토큰만, DB 에는 SHA-256 해시만 저장합니다. 로그아웃 · 정지 · 탈퇴 즉시 세션 줄을 지우면 끝나서, 토큰 만료를 기다릴 필요가 없습니다. 30일 슬라이딩 만료.
- **앱은 PgBouncer, Flyway 는 PostgreSQL 직접** — PgBouncer transaction 모드에서는 prepared statement · 잠금이 깨지므로 앱은 `prepareThreshold=0` 으로 PgBouncer 에, 마이그레이션은 5432 로 직접 붙습니다.
- **안 쓰는 업로드 자동 정리** — 사진을 올리고 저장하지 않으면 파일만 남습니다. 매일 새벽 작업이 어디에도 쓰이지 않는 파일을 지우고, 지원서 첨부 · 인증 서류 같은 비공개 파일은 기간이 지나면 지웁니다.
- **서버 한 대로 무중단 배포** — `deploy/deploy.sh` 가 새 이미지를 옆에 띄워 `/actuator/health` 가 UP 인지 확인한 뒤 교체합니다. 새 버전이 안 켜지면 지금 버전이 그대로 서비스합니다.
- **관리자 API 는 비관리자에게 404** — 관리자 주소가 있다는 것 자체를 숨기고, 관리자 처리 기록은 INSERT 만 합니다.
- **연락처는 서버에서 뺌** — 볼 권한이 없으면 이메일 · 디스코드 필드를 응답에서 아예 빼서, 화면에서 가리는 것에 기대지 않습니다.

## 테스트

모든 통합 테스트는 **Testcontainers** 로 진짜 PostgreSQL 18 과 S3 호환 저장소를 띄워 실행합니다 (H2 같은 가짜 DB 를 쓰지 않음).

파일 저장소 테스트용 컨테이너가 없어서 직접 만든 라이브러리를 씁니다.
➡ **[testcontainers-rustfs](https://github.com/Vloeiolzlr/testcontainers-rustfs)** — RustFS(S3 호환) 를 Testcontainers 로 띄우는 모듈

```bash
./gradlew test   # Docker Desktop 이 켜져 있어야 함
```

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

```
src/main/java/com/lftall
├── auth · account        # 가입 · 로그인 · 세션 · OAuth · 탈퇴
├── player · org          # 선수 프로필 · 구단
├── posting · application # 모집 공고 · 지원
├── clan · war · board    # 클랜 · 클랜대전 · 대전 게시판
├── tournament            # 대회 정보
├── inbox · notification · discord  # 쪽지 · 알림 · 디스코드 봇
├── admin · report        # 관리자 · 신고
├── upload                # 파일 업로드 · 정리 작업
└── common                # 보안 설정 · 에러 응답 · 공통
src/main/resources/db/migration   # Flyway V1 ~
deploy/                           # 운영 배포 스크립트 · Caddy 설정
```

## 만든 방식

이 프로젝트는 **AI 코딩 에이전트(Claude Code)** 와 함께 만들었습니다.

- **제가 한 것** — 서비스 기획 · 정책 결정 (권한 · 개인정보 · 데이터 보존 기간 등) · 이슈 작성 · 코드 리뷰 · 로컬 테스트 · PR 머지 · 서버 · 도메인 · 배포 구성 · 실제 운영 (장애 대응 · 사용자 문의 · 디스코드 커뮤니티)
- **Claude Code 가 한 것** — 코드 구현과 테스트 작성

작업은 [`CONTRIBUTING.md`](CONTRIBUTING.md) 의 흐름 (이슈 → 브랜치 → 커밋 → PR → Squash merge) 을 따랐고, 결정 기록은 [`PROGRESS.md`](PROGRESS.md) 에 남아 있습니다.

## 관련 저장소

- [lftall-web](https://github.com/Vloeiolzlr/lftall-web) — 프론트엔드 (Next.js 14 · TypeScript · Tailwind)
- [testcontainers-rustfs](https://github.com/Vloeiolzlr/testcontainers-rustfs) — 테스트용 RustFS 컨테이너 모듈
