-- V3: 선수 프로필 · 구단 · 구단 인증 · 공고 · 지원
-- 게임 · 지역은 코드(OW2 · VAL · LOL / KR · ASIA · NA · EU), 포지션 · 티어는 표시값 그대로.
-- 관리자 id 컬럼(decided_by)의 FK 는 admin_accounts 를 만드는 V6 에서 붙입니다.

-- ─────────── 선수 프로필 ───────────
-- 회원당 하나. 처음 저장할 때 만들어짐 (그 전엔 GET /api/players/me → 404).
-- 필수 항목(게임 · 포지션/직무 · 티어 · 지역)을 채워 저장하면 listed = true → 선수 찾기에 노출.
-- 디스코드는 user_identities 에서 읽고, 권한이 없으면 응답에서 뺍니다.
CREATE TABLE player_profiles (
    id                  uuid        PRIMARY KEY DEFAULT uuidv7(),   -- = playerId
    user_id             uuid        NOT NULL UNIQUE REFERENCES users (id),
    nickname            citext      NOT NULL UNIQUE,
    real_name           text,
    birth_year          smallint    CHECK (birth_year BETWEEN 1900 AND 2100),
    game                text        CHECK (game IN ('OW2', 'VAL', 'LOL')),
    roles               text[]      NOT NULL DEFAULT '{PLAYER}'
                                    CHECK (cardinality(roles) >= 1 AND roles <@ ARRAY['PLAYER', 'STAFF']),
    position            text,
    sub_positions       text,
    current_tier        text,
    tier_division       text,
    sub_tiers           jsonb       NOT NULL DEFAULT '[]',   -- [{position, tier, division?}]
    staff_position      text,
    staff_career        text,
    staff_note          text,
    picks               text,
    peak_tier           text,
    level               text        CHECK (level IN ('PRO', 'AMATEUR')),
    region              text        CHECK (region IN ('KR', 'ASIA', 'NA', 'EU')),
    career              text,
    bio                 text,
    team_history        jsonb       NOT NULL DEFAULT '[]',   -- TeamHistoryEntry[]
    awards              jsonb       NOT NULL DEFAULT '[]',   -- PlayerAward[]
    links               jsonb       NOT NULL DEFAULT '[]',   -- PlayerLink[]
    avatar_url          text,
    highlight_thumb_url text,
    open_to_offers      boolean     NOT NULL DEFAULT true,   -- 끄면 목록에서 빠지고 연락처도 가려짐
    listed              boolean     NOT NULL DEFAULT false,
    views               bigint      NOT NULL DEFAULT 0,
    hidden_at           timestamptz,                         -- 신고 처리로 숨김
    hidden_reason       text,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    CHECK (NOT listed OR (game IS NOT NULL AND region IS NOT NULL AND level IS NOT NULL))
) WITH (fillfactor = 85, autovacuum_vacuum_scale_factor = 0.05, autovacuum_analyze_scale_factor = 0.02);

CREATE TRIGGER trg_player_profiles_updated BEFORE UPDATE ON player_profiles
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- 선수 찾기: ?kind=&game=&position=&tier=&region=&level=&open=&q=
CREATE INDEX idx_players_search  ON player_profiles (game, position, current_tier)
    WHERE listed AND hidden_at IS NULL;
CREATE INDEX idx_players_region  ON player_profiles (region, level)
    WHERE listed AND hidden_at IS NULL;
CREATE INDEX idx_players_recent  ON player_profiles (updated_at DESC)
    WHERE listed AND hidden_at IS NULL;
CREATE INDEX idx_players_roles   ON player_profiles USING gin (roles);   -- kind=PLAYER | STAFF
CREATE INDEX idx_players_nick_trgm  ON player_profiles USING gin ((nickname::text) gin_trgm_ops);
CREATE INDEX idx_players_picks_trgm ON player_profiles USING gin (picks gin_trgm_ops);

-- ─────────── 구단 ───────────
-- 구단 계정 하나 = 구단 하나 (owner_user_id UNIQUE).
CREATE TABLE orgs (
    id            uuid        PRIMARY KEY DEFAULT uuidv7(),   -- = orgId
    owner_user_id uuid        NOT NULL UNIQUE REFERENCES users (id),
    name          text        NOT NULL,
    games         text[]      NOT NULL DEFAULT '{}' CHECK (games <@ ARRAY['OW2', 'VAL', 'LOL']),
    level         text        CHECK (level IN ('PRO', 'AMATEUR')),
    region        text        CHECK (region IN ('KR', 'ASIA', 'NA', 'EU')),
    founded       text,
    league        text        CHECK (league IN ('TIER1', 'TIER2', 'AMATEUR')),
    roster_size   int         NOT NULL DEFAULT 0 CHECK (roster_size >= 0),
    staff_size    int         NOT NULL DEFAULT 0 CHECK (staff_size >= 0),
    intro         text,
    discord       text,                                       -- 비로그인 응답에서는 뺌
    email         text,                                       -- 비로그인 응답에서는 뺌
    logo_url      text,
    sections      jsonb       NOT NULL DEFAULT '[]',          -- OrgSection[]
    links         jsonb       NOT NULL DEFAULT '[]',
    verified      boolean     NOT NULL DEFAULT false,
    verified_at   timestamptz,
    hidden_at     timestamptz,
    hidden_reason text,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    CHECK (NOT verified OR verified_at IS NOT NULL)
);

CREATE TRIGGER trg_orgs_updated BEFORE UPDATE ON orgs
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- 공고 검색 ?q= 의 구단명 · 관리자 회원 검색
CREATE INDEX idx_orgs_name_trgm ON orgs USING gin (name gin_trgm_ops);

-- ─────────── 구단 인증 신청 ───────────
CREATE TABLE org_verifications (
    id              uuid        PRIMARY KEY DEFAULT uuidv7(),   -- = verificationId
    org_id          uuid        NOT NULL REFERENCES orgs (id),
    route           text        NOT NULL CHECK (route IN ('BUSINESS', 'LEAGUE', 'LATER')),
    status          text        NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED')),
    applicant_email text        NOT NULL,
    facts           jsonb       NOT NULL DEFAULT '[]',          -- [{k, v}]
    resubmit        boolean     NOT NULL DEFAULT false,
    submitted_at    timestamptz NOT NULL DEFAULT now(),
    decided_by      uuid,                                       -- admin_accounts.id (FK 는 V6)
    decided_at      timestamptz,
    decision_note   text,
    reject_reasons  text[],
    allow_resubmit  boolean,
    CHECK ((status = 'PENDING') = (decided_at IS NULL))
);

-- 구단마다 대기 중인 신청은 하나
CREATE UNIQUE INDEX uq_org_verifications_pending ON org_verifications (org_id) WHERE status = 'PENDING';
CREATE INDEX idx_org_verifications_org    ON org_verifications (org_id, submitted_at DESC);
-- 관리자 심사 목록 · 배지 건수 (/api/admin/counts → verify)
CREATE INDEX idx_org_verifications_status ON org_verifications (status, submitted_at);

-- 인증 서류 — 파일 자체는 uploads (is_private = true)
CREATE TABLE org_verification_docs (
    id              uuid     PRIMARY KEY DEFAULT uuidv7(),   -- = docId
    verification_id uuid     NOT NULL REFERENCES org_verifications (id) ON DELETE CASCADE,
    upload_id       uuid     NOT NULL REFERENCES uploads (id),
    doc_type        text     NOT NULL,                       -- 사업자등록증 · 대회 참가 확인서 …
    pages           smallint NOT NULL DEFAULT 1 CHECK (pages >= 1)
);

CREATE INDEX idx_org_verification_docs_verification ON org_verification_docs (verification_id);
CREATE INDEX idx_org_verification_docs_upload       ON org_verification_docs (upload_id);

-- ─────────── 공고 ───────────
-- 마감일은 날짜 + 기준 시간대, closes_at = 그 시간대의 마감일 자정을 UTC 로 (자동 마감 작업이 이걸 봄).
-- 숨김(hidden_at)은 status 와 따로 → 숨김 해제하면 원래 상태 그대로.
CREATE TABLE postings (
    id              uuid        PRIMARY KEY DEFAULT uuidv7(),   -- = postingId
    org_id          uuid        NOT NULL REFERENCES orgs (id),
    kind            text        NOT NULL DEFAULT 'PLAYER' CHECK (kind IN ('PLAYER', 'STAFF')),
    title           text        NOT NULL,
    game            text        NOT NULL CHECK (game IN ('OW2', 'VAL', 'LOL')),
    position        text        NOT NULL,                       -- 선수는 포지션, 스태프는 직무
    required_tier   text,                                       -- 선수는 요구 티어, 스태프는 요구 경력
    employment_type text        NOT NULL CHECK (employment_type IN ('정규', '계약', '트라이아웃')),
    level           text        NOT NULL CHECK (level IN ('PRO', 'AMATEUR')),
    region          text        NOT NULL CHECK (region IN ('KR', 'ASIA', 'NA', 'EU')),
    description     text        NOT NULL DEFAULT '',
    sections        jsonb       NOT NULL DEFAULT '[]',          -- PostingSection[] (이미지 블록은 URL)
    status          text        NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'CLOSED')),
    deadline        date,                                       -- null = 상시모집
    deadline_tz     text,
    closes_at       timestamptz,
    views           bigint      NOT NULL DEFAULT 0,
    hidden_at       timestamptz,
    hidden_reason   text,
    closed_at       timestamptz,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    CHECK ((deadline IS NULL) = (deadline_tz IS NULL) AND (deadline IS NULL) = (closes_at IS NULL))
) WITH (fillfactor = 85, autovacuum_vacuum_scale_factor = 0.05, autovacuum_analyze_scale_factor = 0.02);

CREATE TRIGGER trg_postings_updated BEFORE UPDATE ON postings
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- 공고 목록: ?kind=&game=&position=&level=&region=&type= · 모집 중만 · 마감 임박순(상시는 뒤)
CREATE INDEX idx_postings_list   ON postings (kind, game, position, deadline NULLS LAST)
    WHERE status = 'OPEN' AND hidden_at IS NULL;
CREATE INDEX idx_postings_region ON postings (kind, region, level)
    WHERE status = 'OPEN' AND hidden_at IS NULL;
-- ?status=all (마감 포함) · 관리자 공고 관리 (최근 등록순)
CREATE INDEX idx_postings_recent ON postings (created_at DESC);
-- ?q= 제목 검색 (구단명은 orgs 쪽 인덱스)
CREATE INDEX idx_postings_title_trgm ON postings USING gin (title gin_trgm_ops);
-- 자동 마감 작업 · 관리자 "마감일 지남" 필터
CREATE INDEX idx_postings_closes ON postings (closes_at) WHERE status = 'OPEN';
-- 내 공고 /api/orgs/me/postings
CREATE INDEX idx_postings_org    ON postings (org_id, created_at DESC);

-- ─────────── 지원 ───────────
-- 지원 시점 프로필은 snapshot 에 사본으로. 연락처(이메일 · 디스코드)는 사본이 아니라 지금 값을 읽음.
-- 지원 취소 = canceled_at 기록 → 구단 목록에서 빠짐. 공고를 지우면 지원도 같이 지워짐.
CREATE TABLE applications (
    id             uuid         PRIMARY KEY DEFAULT uuidv7(),   -- = applicationId
    posting_id     uuid         NOT NULL REFERENCES postings (id) ON DELETE CASCADE,
    player_user_id uuid         NOT NULL REFERENCES users (id),
    message        text         NOT NULL DEFAULT '',
    snapshot       jsonb        NOT NULL,                        -- nickname · level · game · position · currentTier · region
    status         text         NOT NULL DEFAULT 'REVIEW' CHECK (status IN ('REVIEW', 'HOLD', 'PASS', 'FAIL')),
    memo           varchar(300),                                 -- 구단 안에서만
    applied_at     timestamptz  NOT NULL DEFAULT now(),
    canceled_at    timestamptz,
    updated_at     timestamptz  NOT NULL DEFAULT now()
) WITH (fillfactor = 90, autovacuum_vacuum_scale_factor = 0.02, autovacuum_analyze_scale_factor = 0.01);

CREATE TRIGGER trg_applications_updated BEFORE UPDATE ON applications
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- 같은 공고에 지원 중인 건 하나 → ALREADY_APPLIED
CREATE UNIQUE INDEX uq_applications_active ON applications (posting_id, player_user_id) WHERE canceled_at IS NULL;
-- 지원자 목록 (공고별 최신순) · 공고 삭제 시 CASCADE
CREATE INDEX idx_applications_posting ON applications (posting_id, applied_at DESC);
-- 내 지원 · 회원 관리의 지원 수
CREATE INDEX idx_applications_player  ON applications (player_user_id, applied_at DESC);

-- 결과 알림 보낸 기록 — "결과마다 한 번" (ApplicationItem.notices)
CREATE TABLE application_notices (
    id             uuid        PRIMARY KEY DEFAULT uuidv7(),
    application_id uuid        NOT NULL REFERENCES applications (id) ON DELETE CASCADE,
    kind           text        NOT NULL CHECK (kind IN ('PASS', 'FAIL')),
    sent_at        timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_application_notices_app ON application_notices (application_id, sent_at);
