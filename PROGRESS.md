# LFTALL 백엔드 진행 상황

> 이 파일은 Claude 와 작업을 이어가기 위한 기록입니다. 조각 하나가 끝날 때마다 갱신하고 커밋하세요.
> 새 대화를 열면 첫 메시지: "PROGRESS.md 기준으로 이어서 하자. 다음은 ○○야."

## 스택 (확정)
- Java 25 (Temurin) · Spring Boot 4.1 · Spring Security 7 · Spring Data JPA (Hibernate 7) · Gradle 9 (Kotlin DSL)
- PostgreSQL 18 + PgBouncer (transaction 모드) · Flyway
- 로컬: Docker Compose (postgres · pgbouncer)
- 기준 문서: 프론트 저장소 `lftall-web` 의 `BACKEND.md` · `API.md` · `src/lib/*.ts`

## 정해진 것 (다시 묻지 않기)
- 패키지: `com.lftall.{도메인}` — 예: `auth`, `player`, `posting`, `org`, `clan`, `war`, `board`, `inbox`, `notification`, `admin`, `upload`, `common`
- 응답 JSON: camelCase · 프론트 타입과 필드 이름 · 선택 여부 똑같이
- 시간: DB 는 UTC (`Instant` / `timestamptz`) · 응답은 ISO 8601 · 화면용 문자열 만들지 않기
- 에러: `{ code, message }` (검증 실패는 400 + `fields`)
- 인증: httpOnly 쿠키 `lftall_session` · `lftall_role`
- 관리자 API: 비관리자에게 404 · 처리 기록은 INSERT 만
- 연락처: 권한 없으면 응답에서 필드를 아예 뺌
- 작업 흐름 · 이름 규칙: `CONTRIBUTING.md` (이슈 → 브랜치 → 커밋 → PR → Squash merge)
- 프로젝트: Group `com.lftall` · 메인 클래스 `com.lftall.LftallApiApplication` · 설정 파일 `application.yaml`
- DB 연결: 앱 → PgBouncer `6432` (`prepareThreshold=0`) · Flyway → PostgreSQL `5432` 직접 (잠금 때문)
- 연결 수: HikariCP 앱 1대당 10 · PgBouncer `DEFAULT_POOL_SIZE` 20 · `MAX_CLIENT_CONN` 500 · PostgreSQL `max_connections` 100
- JPA: `ddl-auto: validate` (테이블은 Flyway 만 만듦) · `open-in-view: false` · `hibernate.jdbc.time_zone: UTC`
- 로컬 Docker 파일: 저장소 루트 `compose.yaml` (DB 이름 · 사용자 · 비밀번호 모두 `lftall`, 로컬 전용)
- PK: `uuid` · 기본값 `uuidv7()` (PostgreSQL 18 내장) — 응답에선 문자열
- Flyway: 도메인별 파일 `V1__common` · `V2__auth_upload` · `V3__player_org_posting` · `V4__clan_war_board` · `V5__inbox_notification` · `V6__admin` (이미 머지된 V 파일은 고치지 않음)
- 고정 값: `text` + `CHECK` (PostgreSQL ENUM 안 씀) · 게임 · 지역은 코드(`OW2`·`KR`), 포지션 · 티어는 표시값 그대로
- 클랜대전 리그 · 랭킹: **게임 + 서버**별
- 구단 계정 1개 = 구단 1개 (`orgs.owner_user_id` UNIQUE)
- 지원자 목록 연락처(이메일 · 디스코드): 지원 시점 스냅샷이 아니라 **지금 값**
- 지원 취소한 선수는 같은 공고에 **다시 지원 가능** (취소한 지원은 기록으로 남음)
- 월별 파티션: `ensure_monthly_partitions()` · `drop_old_partitions()` (V1) 을 앱이 매일 `@Scheduled` 로 부름 · `pg_partman` 안 씀 · 처리 기록은 지우지 않음
- 세션: DB `sessions` 표 (V7) · 쿠키 값 = 랜덤 토큰, DB 엔 SHA-256 해시만 · 30일, 쓸 때마다 연장(1시간에 한 번만 갱신) · 로그아웃 · 정지 = 줄 삭제
- 프론트 전환기: 쿠키도 주고 `AuthTokens.accessToken` 에 같은 세션 값을 넣음 · 서버는 쿠키 · `Authorization: Bearer` 둘 다 받음 (응답 모양 그대로)
- API.md 에 없는 주소 추가: `POST /api/auth/logout` · `GET /api/auth/me` · OAuth 시작 `GET /oauth2/authorization/{google|discord}`
- 구글 · 디스코드로 처음 로그인하면 PLAYER 로 가입 · 같은 이메일 회원이 있으면 제공자가 "확인된 이메일"일 때만 연결 · 끝나면 `WEB_URL` + next(없으면 `/postings`·`/me/org`), 실패는 `/login?error=코드`
- `lftall_role` 쿠키는 서명 없이 `PLAYER`·`ORG`·`ADMIN` 그대로 (프론트 middleware 가 값 그대로 비교 · httpOnly · 실제 권한은 서버가 세션으로 확인) — 2026-10-11 결정
- 에러 code: `INVALID_CREDENTIALS`(401) · `EMAIL_TAKEN`(409) · `TERMS_REQUIRED` · `INVALID_ROLE` · `VALIDATION_FAILED`(400) · `ACCOUNT_SUSPENDED` · `ACCOUNT_WITHDRAWING`(403) · `UNAUTHORIZED`(401) · `NOT_FOUND`(404)
- 탈퇴 대기(30일) 중인 회원은 로그인 막음 (`ACCOUNT_WITHDRAWING` 403, 로그인으로 탈퇴 취소 안 됨) — 2026-10-11 결정
- 가입의 `mainGameTitle` · `gameTitles` 는 아직 저장 안 함 → 선수 프로필(2-2) · 구단(3) 단계에서
- 비밀번호 8자 이상 · 가입 이메일 인증은 나중 · 관리자 2단계 인증(TOTP)은 6단계에서
- 권한: `/api/admin/**` ADMIN 만 (아니면 404) · GET `/api/**` 열림 · 나머지 로그인 필요 · "내 것" GET(…/me)은 컨트롤러에 `@PreAuthorize("isAuthenticated()")` · 로그인한 사람은 `@AuthenticationPrincipal AuthSession`
- 에러: `common.error.ApiException` 을 던지면 `GlobalExceptionHandler` 가 `{ code, message }` 로 바꿈
- 관리자 id 컬럼(`decided_by` 등)의 FK 는 `admin_accounts` 를 만드는 V6 에서 붙임
- 스키마 제안서: 프로젝트 파일 `issue-3/schema-proposal.md`
- 업로드: `POST /api/uploads` multipart `file` + **`purpose`**(필수, `AVATAR`·`HIGHLIGHT`·`ORG_LOGO`·`VERIFY_DOC`·`POSTING_IMAGE`·`RECRUIT_IMAGE`·`WAR_SHOT`) → 201 `{ url }` · 프론트 `uploadFile` 은 7단계(연결)에서 purpose 인자 추가 — 2026-10-11 결정
- 업로드 제한: 이미지는 PNG·JPG·WEBP 만(GIF 안 받음) · 형식은 파일 앞부분(매직 바이트)으로 판단 · AVATAR · ORG_LOGO 5MB, 나머지 10MB · 인증 서류는 PDF·PNG·JPG·WEBP
- 업로드 저장소: 로컬 RustFS(`compose.yaml`, MinIO 이미지 배포 끝나서 대신) · 운영 S3/R2 는 나중에 (환경 변수만) · 버킷 `lftall-public`(누구나 읽기) · `lftall-private`
- 인증 서류 url = `{API_URL}/api/admin/uploads/{id}` → 관리자만 302 서명 URL(5분), 아니면 404 · 배너 업로드 `POST /api/admin/uploads` 는 6단계
- 업로드는 로그인한 누구나 가능 · 역할 · 소유자 확인은 그 주소를 저장하는 API(프로필 · 구단 · 공고)에서 `uploads.owner_user_id` 로
- 업로드 에러 code: `INVALID_PURPOSE` · `FILE_REQUIRED` · `FILE_TOO_LARGE` · `UNSUPPORTED_FILE_TYPE` · `INVALID_FILE`(400)
- (작업하면서 정한 것을 여기에 추가)

## 완료
- [x] 0단계: 프로젝트 세팅 (#1)
  - [x] Temurin 25 설치 확인 (`java -version` → 25.0.4.1)
  - [x] Spring Initializr 로 프로젝트 생성 (Boot 4.1 · Gradle Kotlin · Java 25)
  - [x] `compose.yaml` (postgres 18 · pgbouncer) · `application.yaml`
  - [x] 로컬 실행 확인 (`./gradlew test` 통과 · `bootRun` 후 `GET /actuator/health` → 401, 아직 Security 기본값)
- [x] 1단계: 패키지 구조 · DB 스키마 · Flyway V1~V6 (#3 · PR #4)
- [x] 2단계-1: 인증 · 세션 · 권한 (#5 · PR #6)

## 진행 중
- [ ] 2단계-2: 공용 파일 업로드 (#7, 브랜치 `feat/7-upload`)
  - [x] 조각 1: `compose.yaml` RustFS · `build.gradle.kts` AWS SDK v2 S3 · `application.yaml` (multipart 10MB · `lftall.storage`)
  - [x] 조각 2: `upload/FileType` (매직 바이트 · 이미지 가로세로) · `UploadPurpose` (용도별 크기 · 형식 · 비공개)
  - [x] 조각 3: `upload/FileStorage` (S3 연결 · 버킷 만들기 · 서명 URL) · `TestcontainersConfiguration` (테스트용 RustFS)
  - [x] 조각 4: `UploadService` · `UploadController` · `GlobalExceptionHandler` (업로드 크기 초과 400)
  - [x] 조각 5: `UploadFlowTest` (공개 이미지 · 인증 서류 관리자만 · 크기 · 형식 · 용도 · 로그인 에러)
  - [ ] PR

## 다음
2. 선수 프로필 → 공고 → 지원 → 지원자 처리
3. 구단 인증 · 구단 관리
4. 클랜 → 클랜원 모집 글 → 클랜대전 (리그 배정 · 승강전 · 레이팅) → 대전 게시판 → 신청함
5. 알림 (사이트 알림 목록 → 이메일 · 디스코드 DM)
6. 관리자 (심사 · 신고 · 분쟁 · 회원 · 공고 · 배너 · 공지 · 관리자 계정 · 처리 기록)
7. 프론트 연결 확인 (`NEXT_PUBLIC_API_BASE_URL=http://localhost:8080`)

## 막힌 것 · 물어볼 것
- (없음)

## 마지막 작업
- 날짜: 2026-10-11
- 한 일: 2단계-2 조각 5 — 업로드 통합 테스트 · PROGRESS.md
