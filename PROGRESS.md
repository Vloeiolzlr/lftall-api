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
- 가입하면 PLAYER 는 선수 프로필 줄(닉네임 · `mainGameTitle`), ORG 는 `orgs` 줄(`orgName` · `gameTitles`)을 바로 만듦 (구글 · 디스코드 첫 로그인도 프로필 만듦) — 2026-10-11 결정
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
- 선수 프로필: `GET /api/players/{id}` · `PATCH /api/players/{id}` (본인 PLAYER 만) · `PATCH /api/players/{id}/offers` · `{id}` 자리에 `me` = 내 프로필 (`GET /api/players/me` 는 API.md 에 없던 주소) — 2026-10-11 결정
- isNew = 한 번도 PATCH 안 함 (V8 `first_saved_at`) · 조회수는 본인 아닌 사람이 열 때마다 +1 (조회수만 오를 땐 `updated_at` 안 바뀜, V8 트리거)
- 닉네임: 대소문자 무시하고 하나 · 가입 · 수정 때 겹치면 409 `NICKNAME_TAKEN` · 구글 · 디스코드 첫 로그인은 뒤에 숫자 4자리 · 닉네임을 바꾸면 `users.display_name` 도 같이
- 프로필 `discord` = 연결한 디스코드 아이디 (PATCH 로 못 바꿈) · 비로그인 → 뺌 · 로그인 → `openToOffers` 켜졌을 때만 · 본인 → 항상
- 신고로 숨긴 프로필(`hidden_at`)은 본인 말고 404 · 필수 항목(게임 · 지역 · 레벨 + 선수면 포지션 · 티어, 스태프면 직무)이 차면 `listed = true` (선수 찾기 노출)
- 프로필 사진 · 하이라이트 url 은 내가 그 용도(AVATAR · HIGHLIGHT)로 올린 공개 파일만 · 아니면 400 `INVALID_UPLOAD` · 남의 프로필 수정은 403 `NOT_PROFILE_OWNER`
- 게임 · 지역은 `common.Codes` 로 코드 ↔ 표시값 (요청은 둘 다 받고 응답은 표시값)
- 공고: `POST /api/postings` (ORG 만, 201 `{ postingId }`) · `PATCH /api/postings/{id}` (`{ postingId }`) · `DELETE` · `PATCH …/close` · `…/reopen` (204, API.md 의 POST 줄은 틀림) — 올린 구단만, 아니면 403 `NOT_POSTING_OWNER` · 구단이 아니면 403 `NOT_ORG` — 2026-10-11 결정
- 공고 요청 = 프론트 `PostingForm.tsx` 의 `PostingFormValues` 그대로 (`game` · `tier` · `career` · `always` · `discord` · `email` · `blocks`) · 스태프 공고는 `career` 가 `requiredTier` 자리에 · 인증 안 된 구단도 등록 가능(구단 인증 단계에서 다시)
- 공고 연락처: V9 `postings.contact_discord` · `contact_email` (하나는 필수) → 상세의 `org.discord` · `org.email` · 비로그인이면 뺌
- 공고 마감일: 날짜 + 올린 사람 `users.timezone` · 마감일 당일까지 모집, 다음 날 0시(그 시간대)가 `closes_at` · 지난 공고는 읽을 때 `CLOSED` + 자동 마감 작업이 5분마다 DB 값도 `CLOSED` 로 · 지난 공고 다시 모집 · 지난 날짜로 등록은 400 `DEADLINE_PASSED`
- 목록 카드 `description` = 첫 문단 블록 앞 200자 · 이미지 블록은 내가 `POSTING_IMAGE` 로 올린 url 만 (400 `INVALID_UPLOAD`)
- 숨긴 공고 · 숨긴 구단의 공고는 목록에서 빠지고 올린 구단 말고 404 · 남이 상세를 열면 조회수 +1 · 내 공고(`/api/orgs/me/postings`)만 `views` 포함
- `GET /api/players/{id}/matches`: 게임 · 레벨 · 지역이 같고 포지션(선수) · 직무(스태프)가 같은 모집 중 공고 20개까지, 마감 임박순
- 지원: `POST /api/postings/{id}/applications` (PLAYER 만, 201 `{ applicationId, appliedAt }`) · `GET` · `DELETE …/applications/me` (지원 중이 아니면 404) — 2026-10-12 결정
- 지원 에러 code: `NOT_PLAYER`(403) · `POSTING_CLOSED`(400) · `PROFILE_INCOMPLETE`(400) · `ALREADY_APPLIED`(409) · 없거나 숨긴 공고 404
- `PROFILE_INCOMPLETE` = 선수 목록 노출 조건과 같음 (게임 · 지역 · 레벨 + 선수면 포지션 · 티어, 스태프면 직무) · 스태프 공고는 STAFF 역할도 필요 · 공고와 게임이 달라도 지원 가능
- 지원 스냅샷(`applications.snapshot`): playerId · 닉네임 · 레벨 · 게임 · 포지션 · 티어 · 지역 (값은 코드, 응답은 표시값) · 스태프 공고면 포지션 = 스태프 직무, 티어 = 스태프 경력 · 메시지 1000자, 비워도 됨
- 시각 `appliedAt` · `notices[].at` 은 UTC ISO (`2026-10-12T04:20:15Z`) — 타입 주석의 `YYYY-MM-DD` 는 7단계(프론트 연결)에서 고침 · `MyApplication` 은 타입대로 status 없음
- 지원자 처리: `GET /api/org/postings/{id}/applications` (취소 제외, 최근 지원순, 연락처는 지금 값 · 영입 제안 꺼도 보임) · `PATCH …/{applicationId}` → `{ notified }` · `PUT …/memo` → 204 (300자, 비우면 지움) — 공고를 올린 구단만 (403 `NOT_POSTING_OWNER`), 마감된 공고도 됨, 그 공고의 지원이 아니면 404
- 결과 알림: PASS · FAIL 이고 마지막으로 보낸 결과와 다를 때만 `application_notices` 에 기록 → `notified: { kind, at }`, 그 외 `notified: null` · **지금은 기록만**, 사이트 알림 · 디스코드 DM · 이메일 발송은 5단계(알림)에서
- 예약 작업: `common.scheduling.SchedulingConfig` (`@EnableScheduling` + ShedLock 7, 잠금은 `shedlock` 표 · DB 시계) · 공고 자동 마감 `posting.PostingCloseJob` 5분마다 (`lftall.jobs.posting-close-interval`, 켜고 1분 뒤 시작)
- 통합 테스트는 DB 를 같이 씀 → 목록 개수를 세는 테스트가 있으니, 공고를 만드는 테스트는 `@AfterEach` 로 지움
- 구단: `GET /api/orgs/me` (ORG 만, `OrgSummary`) · `GET /api/orgs/{id}` (`OrgProfile`, API.md 에 없던 주소 — 수정 화면 초기값) · `POST /api/orgs` · `PATCH /api/orgs/{id}` → `{ orgId }` (`{id}` 자리에 `me` 도 됨) — 2026-10-12 결정
- `POST /api/orgs` = ORG 가입 때 만든 내 구단 줄을 채움 · PLAYER 는 403 `NOT_ORG` (선수 → 구단 역할 바꾸기 없음) · 남의 구단 수정은 403 `NOT_ORG_OWNER`
- 구단 요청 = 프론트 `OrgOnboardingForm.tsx` 의 `OrgFormValues` + `logoUrl` · `verifyFileUrl` · `level` 은 무시하고 `league` 로 정함 (TIER1 · TIER2 → PRO, AMATEUR → AMATEUR) · 지역 · 리그 · 디스코드나 이메일 하나는 필수 · 주소가 빈 채널은 빠짐
- 구단 종목: `gameTitles`(여러 개)가 오면 덮어씀 · `game`(하나, 지금 폼)만 오면 맨 앞(대표)으로 옮기고 나머지 유지
- 구단 로고는 내가 `ORG_LOGO` 로 올린 공개 파일만 (400 `INVALID_UPLOAD`) · `logoUrl` 을 안 보내면 그대로, `""` 이면 지움
- 구단 공개 프로필: 숨긴 구단은 본인 말고 404 · 비로그인이면 `discord` · `email` 뺌 · 인증 서류는 넣지 않음 · `region` · `league` 는 타입 주석대로 코드(`KR` · `TIER1`)
- 구단 인증 신청: 저장할 때 `verify` 가 BUSINESS · LEAGUE 면 `org_verifications` 1건 + 서류(`org_verification_docs`) · `verifyRef` 는 facts 로 · 신청 이메일 = 계정 이메일 · 서류 없음 400 `VERIFY_DOC_REQUIRED` · 남의 서류 400 `INVALID_UPLOAD` · 대기 중 409 `VERIFICATION_PENDING` · 반려 + 재제출 불가 409 `RESUBMIT_NOT_ALLOWED` · 인증된 구단도 다시 낼 수 있음 · 막히면 구단 정보 저장도 같이 취소
- 인증 안 된 구단도 공고 등록 가능 (2-4 결정 유지) · 승인 · 반려 · `/api/admin/verifications` 는 6단계
- 클랜: `GET /api/clans/discord/verify?serverId=` (선수만, `DiscordServerCheck`) · `POST /api/clans` (선수만, `{ clanId }`, 심사 대기 PENDING + `clan_reviews` NEW 1건) · `GET /api/clans` (인증 클랜만, 필터 game · server · league · recruiting · q · sort=rating|active|members 서버에서도 처리) · `GET /api/clans/{id}` (`ClanProfile`) — 2026-10-12 결정
- 디스코드 봇: 지금은 `clan.FakeDiscordServerChecker` (서버 id 숫자 17~20자리면 통과 · 끝 000 = 멤버 3명 · 끝 999 = 관리자 아님) · 진짜 봇(JDA) · 봇 초대 콜백은 알림 단계에서 `DiscordServerChecker` 로 바꿔 끼움 · 등록 때도 다시 확인 (조건: 멤버 5명 이상 · 초대한 사람 관리자 · 최근 7일 활동)
- `DiscordServerCheck.age`(화면 문자열) 대신 `createdAt`(UTC ISO, 디스코드 id 에서 꺼냄) — 응답 모양 바뀜, 프론트는 7단계에서
- 클랜 등록: 클랜장은 `clan_members`(LEADER) + 모든 게임 팀 명단에 들어감 · 포지션 · 티어는 선수 프로필 대표 게임이면 거기서, 아니면 빈 값 · 팀은 PENDING (승인되면 ACTIVE)
- 클랜 에러 code: `NOT_PLAYER`(403) · `INVALID_CLAN_TAG` · `DISCORD_SERVER_NOT_FOUND` · `DISCORD_CHECK_FAILED`(400) · `ALREADY_CLAN_STAFF` · `ALREADY_IN_CLAN_GAME` · `CLAN_TAG_TAKEN` · `DISCORD_SERVER_TAKEN` · `DISCORD_SERVER_BLOCKED`(409)
- 한 사람이 관리하는 클랜은 1곳 (심사 중 · 인증 클랜의 클랜장 · 운영진) · 게임마다 클랜 1곳 · 태그는 대소문자 무시 · 반려 · 해체된 클랜의 태그 · 서버는 다시 씀 (재제출 불가 반려 서버만 막음)
- 클랜 프로필: 심사 중 · 반려는 클랜장 말고 404 · `discordInvite` 는 클랜원만 · `requests` 는 클랜장 · 운영진만(지금은 `[]`) · `myRequestPending` 은 클랜원이 아닌 선수만 · 대표 팀 = 처음 만든 팀 · `joinedAt` UTC ISO
- 클랜대전 전이라 레이팅 1000 · 2부 · 순위 0/0 · `matches: []` · 리그 없으면 `"배치 중"` (클랜대전 단계에서 채움) · 승인 · 반려(관리자)는 6단계
- 클랜 가입 신청: `POST /api/clans/{id}/join-requests` · `DELETE …/join-requests/me` · `POST …/join-requests/{requestId}/approve` · `…/decline` (모두 204) — `requests` 표 kind `JOIN` + `clan_team_id` (DB 변경 없음) — 2026-10-12 결정
- 신청 조건: 디스코드를 연결한 선수만 (409 `DISCORD_NOT_LINKED`) · 인증 클랜 · 운영 중 팀만 (심사 중 · 없는 클랜 404, 그 게임 팀이 없으면 400) · 팀이 모집을 닫았으면 409 `TEAM_NOT_RECRUITING` · 메시지 10~1000자 · 티어 · 포지션이 모집 조건에 못 미쳐도 막지 않음 (화면이 경고)
- 게임마다 클랜 1곳 (409 `ALREADY_IN_CLAN_GAME`) · 팀마다 대기 신청 1개 (409 `JOIN_REQUEST_PENDING`) · 다른 클랜 같은 게임에 동시에 대기는 됨 · 거절 · 취소 · 만료 뒤 바로 다시 신청 가능
- 받은 신청은 48시간(`expires_at`) 답이 없으면 `CLOSED` — 읽을 때도 기한 지난 건 대기 아님 + `clan.JoinRequestExpireJob` 5분마다 DB 값 정리 (`lftall.jobs.join-expire-interval`)
- 승인 · 거절: 클랜장 · 운영진만 (403 `NOT_CLAN_STAFF`) · 이미 처리 · 만료된 신청 409 `REQUEST_NOT_PENDING` · 승인하면 `clan_members`(MEMBER, 이미 클랜원이면 그대로) + 팀 명단(신청한 포지션 · 티어) · 그 사람이 같은 게임으로 넣어 둔 다른 대기 신청은 `CLOSED` · 승인 순간 이미 그 게임 클랜이 있으면 409 `ALREADY_IN_CLAN_GAME`
- 클랜 프로필 `requests` = 대기 신청 최신순 (`JoinRequest.when` 은 UTC ISO, 타입 주석과 다르면 7단계에서) · 신청자 디스코드는 신청함 단계에서 · 알림 · DM 은 `requests` 의 안 읽음 표시까지만 (발송은 5단계)
- 선수 프로필 `clan` 배지: 인증 클랜만 · 여러 곳이면 대표 게임 팀이 있는 클랜, 없으면 먼저 들어간 곳 · 없으면 빠짐
- 클랜 관리: `GET /api/clans/me/manage` · `PATCH /api/clans/{id}` · `PATCH|DELETE /api/clans/{id}/members/{playerId}` · `POST /api/clans/{id}/transfer` · `DELETE /api/clans/{id}` — DB 변경 없음 — 2026-10-12 결정 (#21)
- 관리 화면: 인증 클랜의 클랜장 · 운영진만, 아니면 404 (프론트 `getMyManagedClan` 이 null 로 바꿈) · 비로그인 401 · `myRole` 은 소문자 leader · staff
- `ManageJoinRequest.experience`(화면 문자열) 대신 `warMatches`(클랜대전 경기 수 합계, 지금은 0) — 응답 모양 바뀜, 프론트는 7단계 · `discord` = 연결된 디스코드 아이디
- 설정 PATCH 는 보낸 칸만 바꿈: `recruit`(게임 팀별) · `open/want/minTier`(대표 팀, 같은 요청에 `recruit[대표 게임]` 이 있으면 그쪽 우선) · `response` · `autoDecline` 은 운영진도 / `name` · `tag` · `intro` · `schedule` 은 클랜장만 (403 `NOT_CLAN_LEADER`) · 타입 주석의 `PUT …/divisions/{game}/recruit` 는 안 만듦
- 이름 · 태그는 합쳐서 마지막 변경 후 30일에 1번 (409 `NAME_CHANGE_TOO_SOON`, `name_changed_at`) · 관리자 재심사 없음 · `autoDecline` 은 저장만 (가입 신청 차단은 티어 순서표를 만들 때)
- 역할 바꾸기 · 클랜장 넘기기는 클랜장만 · 대상은 이 클랜 클랜원 (아니면 404) · 다른 클랜의 클랜장 · 운영진이면 409 `ALREADY_CLAN_STAFF` · LEADER 로 바꾸기는 넘기기로만 (400) · 넘기면 나는 운영진, 팀장은 그대로
- 내보내기: 클랜장은 운영진 · 클랜원, 운영진은 클랜원만 (403 `NOT_CLAN_LEADER`) · 클랜장은 못 내보냄 (400) · 팀장이던 팀은 클랜장에게 · 팀 명단에서도 빠짐 · 바로 다시 신청 가능
- 해체: 클랜장만 · 인증 · 심사 중 클랜 (남의 심사 중 클랜은 404) · `DISBANDED` 로 남김 (프로필 404) · 클랜원 · 명단 지움 · 대기 가입 신청 · 열린 모집 글 마감 · 태그 · 디스코드 서버 다시 쓸 수 있음 · 되돌리기 없음
- 디스코드 클랜원 역할 회수 · 알림은 로그만 (발송은 5단계)
- 클랜원 모집 글: `GET /api/clans/me/role` · `GET /api/clans/me/brief` · `POST|PATCH|DELETE /api/clans/{clanId}/recruits[/{recruitId}]` · `POST …/{recruitId}/close` · `GET /api/clans/{clanId}/recruits?status=ALL` (관리 탭 `MyRecruitRow[]`, API.md 에 없던 것 추가) · `GET /api/recruits` · `GET /api/recruits/{id}` · `POST|DELETE /api/recruits/{id}/join` — V10 (`deleted_at` · `closed_at` · 클랜당 OPEN 1개 인덱스) — 2026-10-12 결정 (#23)
- 쓰기 · 수정 · 마감 · 삭제 · 관리 탭: 인증 클랜의 클랜장 · 운영진만 (403 `NOT_CLAN_STAFF`, 심사 중 클랜 404) · 게시 중(OPEN) 글은 클랜당 1개 (409 `RECRUIT_ALREADY_OPEN`) · 임시저장 제한 없음 · POST 201 `{ recruitId }`, PATCH `{ recruitId }`
- 게시는 제목 4~40자 · 본문 600자 · 기타 게임 5개 · 20자 · 활동 / 조건은 정해진 값만 · 임시저장은 길이만 · 홍보 이미지는 내가 `RECRUIT_IMAGE` 로 올린 공개 파일만 (400 `INVALID_UPLOAD`, 안 바뀐 이미지는 다시 안 봄) + 원본 가로 · 세로 · GIF 안 받음 (프론트 `RECRUIT_IMAGE_TYPES` 는 7단계에서)
- 마감일: `closesAt`(YYYY-MM-DD)을 글쓴이 시간대로 읽고 그날 끝까지 열림 · 오늘~31일 뒤 · 상시면 null · `close` 값은 화면용이라 안 봄 · 지나면 읽을 때 CLOSED + `clan.RecruitCloseJob` 5분마다 (`lftall.jobs.recruit-close-interval`)
- 마감된 글 수정 · 재게시 409 `RECRUIT_CLOSED` · 게시 중 아닌 글 마감 409 `RECRUIT_NOT_OPEN` · 삭제 = 숨김(`deleted_at`, 어디서도 404) + 대기 가입 신청 `CLOSED` · 마감해도 대기 신청은 그대로 (48시간 만료)
- 상세: 그 클랜 클랜장 · 운영진(owner)은 임시저장 · 마감 글도 봄, 나머지는 게시 중 · 안 숨긴 글만 (아니면 404) · 조회수는 owner 아닌 사람이 볼 때 +1 · `joinCount` 는 owner 만 (취소 뺀 받은 신청 수) · 이미지 칸은 없으면 빠짐 · `teams[].record` 는 `"18승 7패"` 대신 `{ w, l }` (응답 모양 바뀜, 프론트는 7단계) · `logo` 는 목업과 같은 경로
- 목록: 인증 클랜의 게시 중 글, 최근 게시 순 · 필터 game · server · act · cond · q (제목 · 클랜 이름 · 태그) 서버에서도 처리 · `games` 는 운영 중 팀 게임 · `servers` 는 팀 서버
- `me/role`: 인증 클랜에서 가장 높은 역할, 비로그인 · 없음이면 `{ role: null }` · `me/brief`: 내가 클랜장 · 운영진인 인증 클랜, 없으면 404
- 모집 글 가입 신청: `requests` kind `JOIN` + `recruit_id` (팀 없음, 관심 게임은 `payload.interestGames`, 포지션 · 티어는 신청 때 프로필 사본) · 선수만 · 디스코드 연결 필수 · 이미 그 클랜 클랜원 409 `ALREADY_CLAN_MEMBER` · 글마다 대기 1개 409 `JOIN_REQUEST_PENDING` · 관심 게임은 그 클랜 팀 게임 중에서 (0개도 됨) · 한마디 0~150자 · 마감 글 409 `RECRUIT_CLOSED` · 48시간 만료는 4-2 와 같음
- 모집 글 신청 승인 · 거절은 기존 `…/join-requests/{requestId}/approve|decline` · 관리 화면 · 클랜 프로필 신청 목록에 `game` 없이 보임 · 승인하면 클랜원 + 관심 게임 팀 명단 (포지션 · 티어는 프로필 대표 게임과 같을 때만) · 그 게임으로 다른 클랜에 있으면 409 `ALREADY_IN_CLAN_GAME` · 관심 게임 없으면 클랜원만
- 클랜대전 기본: `GET /api/clan-wars/me` · `POST /api/clan-wars/{id}/accept|decline` · `DELETE /api/clan-wars/{id}` · `PUT …/lineup` · `POST …/report` — 패키지 `com.lftall.war` · DB 변경 없음 — 2026-10-12 결정 (#25)
- 대전은 게임 팀 단위 · 그 클랜 클랜장 · 운영진 또는 그 팀 팀장만 (클랜원이면 403 `NOT_CLAN_STAFF`, 남이면 404) · 화면의 "우리 클랜" = 내가 클랜장 · 운영진인 인증 클랜, 없으면 내가 팀장인 클랜 (없으면 404)
- 대전 만들기는 서비스 안쪽 `WarService.create` 만 (대전 게시판 단계에서 연결, `POST /api/clan-wars` 는 안 만듦) · 같은 게임 · 서버의 다른 클랜 운영 중 팀끼리 · 방식은 게임별 (오버워치 3판 · 5판 / 발로란트 단판 · 3판 / 롤 단판 · 3판 · 5판) · PROPOSED(받은 쪽 INCOMING · 보낸 쪽 OUTGOING) 또는 바로 SCHEDULED
- 받은 신청: 받은 팀이 수락 → SCHEDULED · 거절 → CANCELED (보낸 쪽은 409 `WAR_NOT_INCOMING`) · 보낸 팀만 취소 (409 `WAR_NOT_OUTGOING`) · 만든 뒤 48시간 또는 경기 시각 중 빠른 쪽이 지나면 화면에서 빠지고 `war.WarJob` 이 CANCELED (5분마다, `lftall.jobs.war-interval`)
- 출전 명단: `members` = 그 팀 명단 닉네임 · 오버워치 탱1 딜2 힐2 · 발로란트 아무 5명 · 롤 탑 · 정글 · 미드 · 원딜 · 서포터 1명씩 · 포지션마다 앞에 온 사람이 주전, 나머지 교체 (2명까지) · 틀리면 400 `LINEUP_INVALID` · SCHEDULED 이고 경기 전에만 (409 `LINEUP_LOCKED`) · 응답은 주전 먼저
- 평균 티어: 주전 티어 이름 순서 번호 평균(반올림)이 리그보다 2칸 이상 높으면 400 `LINEUP_TIER_TOO_HIGH` · 빈 티어는 뺌 · 배치 중이면 검사 안 함
- 결과: 경기 시각이 지나야 (409 `WAR_NOT_STARTED`) · 우리 기준 `"3 : 2"` (`"3:2"` 도 받음), 방식별 고를 수 있는 값만 · 상대가 넣기 전엔 고칠 수 있음 · 같으면 확정, 다르면 DISPUTE + `clan_war_disputes` MISMATCH (판정은 6단계) · 그 뒤 입력 409 `WAR_NOT_REPORTABLE` · 스크린샷은 내가 `WAR_SHOT` 으로 올린 공개 파일 5장까지 (`clan_war_evidence`)
- 한쪽만 입력: 처음 입력 + 48시간(`auto_confirm_at`)에 `WarJob` 이 그 결과로 확정
- 확정: Elo K=32 (승강전 48, 프론트 `ratingDeltas` 와 같은 반올림) · 승패 · `last_match_at` · 명단 선수 `clan_team_members.matches` +1 · 레이팅은 1경기부터 바뀜 · 배치 5경기가 끝나면 그 5경기 주전 평균 티어로 리그 (명단 없으면 팀 명단 평균, 그것도 없으면 골드, `clan_team_league_changes` PLACEMENT) · 승강전에서 아래 리그가 이기면 리그 맞바꿈
- 응답 모양 바뀜 (프론트는 7단계): `when` · `history[].date` 는 UTC ISO · `record` 는 `{ w, l }` · `WarTeam.league`(null = 배치 중) · `placementPlayed` 추가 · `opponents` 는 항상 `[]` · `rank` · `size` 는 같은 게임 · 서버 · 리그 운영 중 팀 레이팅 순 (배치 중 0 · 0) · `req` · `noShow` 는 4-6
- 클랜대전 일정 변경 · 취소 · 노쇼: `POST …/reschedule` · `…/cancel-request` · `…/request/answer` · `DELETE …/request` · `POST …/no-show` · `…/no-show/explain`(새 주소) — `WarRequestService` · `WarRequestRepository` · V11 `clan_wars.proposal_until` — 2026-10-12 결정 (#27)
- 역제안: 받은 신청(INCOMING)에 `reschedule` → 역제안한 팀이 보낸 쪽(a, OUTGOING) · 시각 · 메시지 바뀜 · 답 기한 다시 48시간 (새 경기 시각이 더 빠르면 그때, `proposal_until`) · 몇 번이든 주고받기 · 보낸 쪽이 부르면 409 `WAR_NOT_INCOMING`
- 바꾸려는 시각: 한국 날짜로 내일 0시 ~ 14일 뒤 23:59 (아니면 400)
- 일정 변경 · 취소 요청: SCHEDULED 이고 경기 전만 (409 `WAR_NOT_SCHEDULED`) · 한 경기에 대기 중 하나 (409 `WAR_REQUEST_PENDING`) · 기한 = 24시간 또는 경기 시각 중 빠른 쪽 (취소는 경기 2시간 전까지) · 취소 요청은 경기 2시간 전부터 409 `CANCEL_TOO_LATE` · 사유 필수 100자 · 메시지 300자
- 답 · 철회: 상대 요청에만 답, 내 요청만 철회 (없으면 409 `WAR_NO_REQUEST`) · 변경 동의 → 시각 바뀜 (명단 그대로) · 취소 동의 → CANCELED (지우지 않음, 화면 · 기록 · 레이팅에 안 남음) · 기한 지나면 화면에서 빠지고 `WarJob` 이 EXPIRED (원래 일정)
- `ClanWarMatch.req = { type, by, when?, note? }` (대기 중 요청만, `when` 은 UTC ISO) · `noShow: true` (노쇼 분쟁일 때만, 아니면 빠짐)
- 노쇼 신고: SCHEDULED(아무도 결과 안 넣음) · 경기 시각 ~ 24시간 안 (아니면 409 `NO_SHOW_NOT_ALLOWED`) · 양쪽 누구나 · 내 `WAR_SHOT` 스크린샷 1 ~ 5장 · 설명 1000자 → DISPUTE + `clan_war_disputes` NOSHOW (`explain_until` = 24시간)
- 소명: 신고당한 팀만, 24시간 안에 한 번, 글 필수 · 스크린샷 5장까지 (아니면 409 `EXPLAIN_NOT_ALLOWED`) → 운영팀 판정 대기 (6단계)
- 몰수승: 소명 없이 24시간 → `WarJob` 이 신고한 팀 승리 (단판 1:0 · 3판 2:0 · 5판 3:0) · 레이팅 · 승패 · 배치 · 승강전은 보통 승리와 같고 선수 경기 수는 안 셈 · 분쟁 DECIDED (`decided_by` 없음) · 기록의 `judged` = 운영팀 판정(`decided_by` 있음)만 true
- 명단 자동 채우기는 넣지 않음 (배치 때 명단이 없으면 팀 명단 평균을 씀)
- 대전 게시판: `GET /api/board?game=&server=` · `/api/board/games` · `/api/board/me` · `POST /api/board` · `PATCH /api/board/{id}` · `POST …/close` · `POST · DELETE …/apply` — `com.lftall.board` (`BoardDtos` · `BoardRules` · `BoardRepository` · `BoardService` · `BoardController` · `BoardJob`), DB 변경 없음 — 2026-10-12 결정 (#29)
- 글쓴이: 상대 구함 · 용병 구함 = 그 게임 팀의 클랜장 · 운영진 · 팀장 (403 `NOT_CLAN_STAFF`), 서버 = 팀 서버 · 리그 = 팀 리그 (배치 중이면 명단 평균 티어로 임시 리그, 없으면 골드) · 용병 지원 = 프로필 주 게임만 (그 게임 클랜 명단에 있으면 409 `ALREADY_IN_CLAN_GAME`), 서버 = 프로필 지역 (KR · ASIA · NA)
- 요청에 `game` 추가 (요청 모양 바뀜, 프론트는 7단계) · `needs` 대신 `positions` 도 받음 · 포지션은 게임별 (OW 탱커 · 딜러 · 힐러 / VAL 타격대 · 척후대 · 감시자 · 전략가 / LOL 탑 · 정글 · 미드 · 원딜 · 서포터)
- 글: 제목 60 · 본문 1000 · 경기 시각은 지금 이후 ~ 작성자 시간대로 14일 뒤 23:59 · 방식은 그 게임 것 (용병 지원은 비워도 됨) · 상대 구함 명단 5 ~ 12명 · 용병 구함 명단 1 ~ 12명 + 구하는 포지션 1 ~ 5개 · `minTier` 는 용병 구함만 ("상관없음" = 없음)
- 용병 지원: 포지션 1개, 티어는 프로필에서 (주 포지션 = 현재 티어 + 단계, 나머지 = 부 포지션 티어, 없으면 409 `TIER_MISSING`) · 리그 = 그 티어 이름 · `mercTier = [포지션, 티어]`
- 열린 글 수: 팀마다 3개 · 선수마다 용병 지원 1개 (409 `BOARD_POST_LIMIT`)
- 수정 · 마감: 작성자만 (403 `NOT_BOARD_AUTHOR`) · 열린 글만 (409 `BOARD_POST_CLOSED`) · 종류 · 게임은 못 바꿈 (400) · 마감하면 받은 대기 신청 CLOSED · 수정 알림은 알림 단계
- 자동 내림: 목록은 경기 시각 지난 글을 빼고, `BoardJob`(5분)이 그 글을 CLOSED + 대기 신청 CLOSED · 답 없는 신청도 기한(48시간 또는 경기 시각) 지나면 CLOSED
- 신청 (`requests`): 상대 구함 = `MATCH` (신청 팀 → 글쓴 클랜) · 용병 구함 = `MERC` (선수 → 글쓴 클랜, 포지션 필수 · 글이 구하는 것만) · 용병 지원 = `OFFER` (클랜 팀 → 선수) · 디스코드 연결 필수 (409 `DISCORD_NOT_LINKED`) · 메시지 500자 · 글마다 대기 하나 (409 `BOARD_APPLY_PENDING`) · 우리 글 409 `OWN_BOARD_POST` · 취소 뒤 다시 신청 가능 · 취소할 게 없으면 409 `REQUEST_NOT_PENDING` · 신청 시점 사본은 `payload` (리그 · 승강전 · 팀 명단 / 포지션 · 티어)
- 같은 리그: 상대 구함 신청 팀의 게시판 리그 = 글 리그 (아니면 409 `LEAGUE_MISMATCH`), 승강전 조건이면 통과 · `minTier` 미달은 막지 않음 (프론트 경고만) · 용병 구함에 그 클랜 클랜원이면 409 `ALREADY_CLAN_MEMBER`
- `promo: true`: 보는 팀이 리그 1위이고 글쓴 팀이 바로 위 리그 최하위, 두 리그 모두 배치 끝난 팀 10팀 이상 (한 방향만)
- 응답 모양 바뀜 (프론트는 7단계): `when` → `startsAt` (UTC ISO) · `meta` → `format` · `authorMeta` → `rank`(클랜 글, 배치 중 0) · `warMatches`(선수 글) · `game` · `server` 코드 추가 · `BoardViewer.clan.rank` 숫자 · `BoardGameData.cfg` = `{ game, server }` 코드 (LOL 포함) · `mine` · `promo` 는 로그인했을 때 true 인 것만
- 목록은 로그인 없이도 (`game` · `server` 를 빼면 전체, 경기 시각 순 200개) · `/games` · `/me` 는 선수만 (ORG 403 `NOT_PLAYER`) · `/games` = 내가 다루는 팀 게임마다, 없으면 프로필 주 게임 하나 · `/me` = 처음 만든 팀 게임 기준
- 신청 수락(상대 구함 → 클랜대전 SCHEDULED) · 거절은 신청함 단계, 알림 발송은 알림 단계
- 신청함: `GET /api/inbox` · `GET /api/inbox/count` · `POST /api/inbox/{id}/accept` · `POST …/decline` · `DELETE /api/inbox/{id}` — `com.lftall.inbox` (`InboxDtos` · `InboxRepository` · `InboxService` · `InboxController`), V12 `requests.decided_by_user_id` — 2026-10-12 결정 (#31)
- 받은 신청: 나에게 온 것 · 내가 클랜장 · 운영진인 클랜 앞 (상대 구함 · 용병 구함은 그 글 팀의 팀장도) / 보낸 신청: 내가 보낸 것 · 내가 다루는 팀(팀장 · 그 클랜 클랜장 · 운영진)으로 보낸 것 · 최신순 200개 · 클랜대전(`WAR`)은 신청함에 안 나옴 (게시판 상대 구함으로만 생기고 수락하면 바로 SCHEDULED)
- 수락 · 거절은 받은 쪽, 취소는 보낸 쪽만 (안 보이는 신청 · 반대쪽은 404) · 대기 중(기한 안)만 (409 `REQUEST_NOT_PENDING`) · 수락 · 거절한 사람은 `decided_by_user_id`
- 상대 구함 수락: 지금 리그로 다시 검사 (409 `LEAGUE_MISMATCH`, 신청은 대기 그대로, 승강전이면 통과) → 클랜대전 SCHEDULED (a = 신청 팀, 경기 시각 · 방식 = 글, 메시지 300자까지, 승강전이면 promo) → 글 마감 · 그 글의 다른 대기 신청 CLOSED
- 용병 구함 · 용병 지원 수락은 글을 열어 둠 (여러 명) · 용병을 출전 명단에 넣기는 나중 · 가입 신청 수락 · 거절은 클랜 관리 승인 · 거절과 같은 코드 (`ClanJoinService.decide`)
- 상태: 거절은 신청한 쪽에 `CLOSED` · 기한이 지난 대기 신청은 양쪽 다 `CLOSED` · 디스코드: 받은 신청 = 대기 · 수락 동안 신청자 것, 보낸 신청 = 수락된 뒤 수락한 사람 것
- 안 읽음: 목록을 열면 읽음 처리 (응답엔 열기 전 상태) · 결과가 나면 신청한 쪽 다시 안 읽음 · 배지 `{ pending }` = 답하지 않은 받은 신청 수
- 응답 모양 바뀜 (프론트는 7단계): `at` = 신청 시각 (UTC ISO) · `whoMeta` · `targetMeta` · `facts` · `note` 대신 `detail { game, server, startsAt, format, position, tier, minTier, league, promo, rosterSize, interestGames }` (있는 것만) · `war` 없음 · `href` = `/clans/{clanId}` · `/players/{profileId}` · `target` = 글 제목 (팀 가입이면 클랜 이름, 모집 글 가입이면 모집 글 제목)
- (작업하면서 정한 것을 여기에 추가)

## 완료
- [x] 0단계: 프로젝트 세팅 (#1)
  - [x] Temurin 25 설치 확인 (`java -version` → 25.0.4.1)
  - [x] Spring Initializr 로 프로젝트 생성 (Boot 4.1 · Gradle Kotlin · Java 25)
  - [x] `compose.yaml` (postgres 18 · pgbouncer) · `application.yaml`
  - [x] 로컬 실행 확인 (`./gradlew test` 통과 · `bootRun` 후 `GET /actuator/health` → 401, 아직 Security 기본값)
- [x] 1단계: 패키지 구조 · DB 스키마 · Flyway V1~V6 (#3 · PR #4)
- [x] 2단계-1: 인증 · 세션 · 권한 (#5 · PR #6)
- [x] 2단계-2: 공용 파일 업로드 (#7 · PR #8)
- [x] 2단계-3: 선수 프로필 (#9 · PR #10)
- [x] 2단계-4: 공고 (#11 · PR #12)
- [x] 2단계-5: 지원 · 지원자 처리 · 공고 자동 마감 (#13 · PR #14)
- [x] 3단계: 구단 등록 · 수정 · 인증 신청 (#15 · PR #16)
- [x] 4단계-1: 클랜 등록 · 조회 (#17 · PR #18)
- [x] 4단계-2: 클랜 가입 신청 (#19 · PR #20)
- [x] 4단계-3: 클랜 관리 (#21 · PR #22)
- [x] 4단계-4: 클랜원 모집 글 (#23 · PR #24)
- [x] 4단계-5: 클랜대전 기본 (#25 · PR #26)
- [x] 4단계-6: 클랜대전 일정 변경 · 취소 · 노쇼 (#27 · PR #28)
- [x] 4단계-7: 대전 게시판 (#29 · PR #30)

## 진행 중
- [ ] 4단계-8: 신청함 (#31, 브랜치 `feat/31-inbox`)
  - [x] 조각 1: V12 · `FlywayMigrationTest` · `InboxDtos`
  - [x] 조각 2: `InboxRepository` · `BoardService` (상대 구함 수락)
  - [x] 조각 3: `InboxService` · `InboxController`
  - [x] 조각 4: `InboxFlowTest` · PROGRESS.md
  - [ ] PR

## 다음
5. 알림 (사이트 알림 목록 → 이메일 · 디스코드 DM)
6. 관리자 (심사 · 신고 · 분쟁 · 회원 · 공고 · 배너 · 공지 · 관리자 계정 · 처리 기록)
7. 프론트 연결 확인 (`NEXT_PUBLIC_API_BASE_URL=http://localhost:8080`)

## 막힌 것 · 물어볼 것
- (없음)

## 마지막 작업
- 날짜: 2026-10-12
- 한 일: 4-8 신청함 — 받은 · 보낸 신청 목록 · 배지 개수 · 수락 · 거절 · 취소, 상대 구함 수락 → 클랜대전 SCHEDULED, 디스코드 공개 (테스트 53개 통과)
- 남은 것: 진짜 디스코드 봇 · 디스코드 연결 `POST /api/me/discord` (지금은 디스코드 로그인 회원만 연결됨) · 파티션 함수(`ensure_monthly_partitions` · `drop_old_partitions`)를 부르는 예약 작업은 아직 없음 → 알림 단계에서 붙이기 · 프론트 `uploadFile` 에 purpose, 구단 폼 여러 종목 선택, 클랜대전 화면의 시각 · 리그 표시 · 소명 버튼(`no-show/explain`), 게시판 요청의 `game` · 응답 모양(`startsAt` · `format` · `rank`), 신청함 응답 모양(`at` ISO · `detail`)은 7단계(프론트 연결)에서 · 신청 · 수락 · 노쇼 소명 요청 · 게시판 수정 알림은 알림 단계에서 · 용병을 클랜대전 출전 명단에 넣기는 나중
