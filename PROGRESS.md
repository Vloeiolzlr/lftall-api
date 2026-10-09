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
- (작업하면서 정한 것을 여기에 추가)

## 완료
- (아직 없음)

## 진행 중
- [ ] 0단계: 프로젝트 세팅
  - [ ] Temurin 25 설치 확인 (`java -version`)
  - [ ] Spring Initializr 로 프로젝트 생성 · 첫 커밋
  - [ ] `docker-compose.yml` (postgres 18 · pgbouncer) · `application.yml`
  - [ ] 로컬 실행 확인 (`./gradlew bootRun` → `GET /actuator/health`)

## 다음
1. 1단계: 패키지 구조 · DB 스키마 · 인덱스 · Flyway `V1__init.sql` (알림 · 처리 기록은 월별 파티션)
2. 인증 · 세션 · 권한 (이메일 + 구글 + 디스코드 OAuth)
3. 업로드 (`POST /api/uploads`) → 선수 프로필 → 공고 → 지원 → 지원자 처리
4. 구단 인증 · 구단 관리
5. 클랜 → 클랜원 모집 글 → 클랜대전 (리그 배정 · 승강전 · 레이팅) → 대전 게시판 → 신청함
6. 알림 (사이트 알림 목록 → 이메일 · 디스코드 DM)
7. 관리자 (심사 · 신고 · 분쟁 · 회원 · 공고 · 배너 · 공지 · 관리자 계정 · 처리 기록)
8. 프론트 연결 확인 (`NEXT_PUBLIC_API_BASE_URL=http://localhost:8080`)

## 막힌 것 · 물어볼 것
- (없음)

## 마지막 작업
- 날짜: —
- 한 일: —
- 다음에 할 첫 파일: —
