-- V2: 회원 · 로그인 수단 · 알림 스위치 · 업로드
-- 세션 표는 2단계(인증)에서 방식을 정한 뒤 따로 추가합니다.

-- ─────────── 회원 ───────────
CREATE TABLE users (
    id                    uuid        PRIMARY KEY DEFAULT uuidv7(),
    email                 citext      NOT NULL UNIQUE,
    password_hash         text,                          -- null 이면 구글 · 디스코드로만 로그인
    role                  text        NOT NULL CHECK (role IN ('PLAYER', 'ORG', 'ADMIN')),
    display_name          text        NOT NULL,
    status                text        NOT NULL DEFAULT 'ACTIVE'
                                      CHECK (status IN ('ACTIVE', 'SUSPENDED', 'WITHDRAWING')),
    suspended_until       timestamptz,                   -- 기간 정지 끝나는 시각
    suspend_perm          boolean     NOT NULL DEFAULT false,  -- 영구 정지 (SUPER 만)
    warn_count            int         NOT NULL DEFAULT 0 CHECK (warn_count >= 0),
    withdraw_requested_at timestamptz,                   -- 탈퇴 대기 시작 → 30일 뒤 개인정보 삭제
    timezone              text        NOT NULL DEFAULT 'Asia/Seoul',  -- IANA 이름
    marketing_opt_in      boolean     NOT NULL DEFAULT false,         -- 이벤트 공지 수신 동의
    terms_agreed_at       timestamptz,
    last_seen_at          timestamptz,
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    CHECK (status <> 'SUSPENDED' OR suspend_perm OR suspended_until IS NOT NULL),
    CHECK (status <> 'WITHDRAWING' OR withdraw_requested_at IS NOT NULL)
);

CREATE TRIGGER trg_users_updated BEFORE UPDATE ON users
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- 관리자 회원 관리: ?role=&status= · 최근 가입순 / ?q= 이메일 · 이름 검색
CREATE INDEX idx_users_role_status ON users (role, status, created_at DESC);
CREATE INDEX idx_users_email_trgm  ON users USING gin ((email::text) gin_trgm_ops);
CREATE INDEX idx_users_name_trgm   ON users USING gin (display_name gin_trgm_ops);
-- 정지 기간 끝난 회원 자동 해제 작업
CREATE INDEX idx_users_suspend_end ON users (suspended_until) WHERE status = 'SUSPENDED' AND NOT suspend_perm;
-- 탈퇴 대기 30일 지난 회원 정리 작업
CREATE INDEX idx_users_withdraw    ON users (withdraw_requested_at) WHERE status = 'WITHDRAWING';

-- ─────────── 로그인 수단 (구글 · 디스코드) ───────────
-- 디스코드로 가입한 경우와 나중에 "디스코드 연결"한 경우 모두 이 표에 한 줄.
-- 연결 해제(DELETE /api/me/discord) = 디스코드 줄 삭제.
CREATE TABLE user_identities (
    id               uuid        PRIMARY KEY DEFAULT uuidv7(),
    user_id          uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    provider         text        NOT NULL CHECK (provider IN ('GOOGLE', 'DISCORD')),
    provider_user_id text        NOT NULL,   -- 구글 sub · 디스코드 user id
    handle           text,                   -- 디스코드 아이디 (예: haewol#2041 · @sora_tank)
    display_name     text,
    linked_at        timestamptz NOT NULL DEFAULT now(),
    UNIQUE (provider, provider_user_id),     -- 같은 디스코드 계정을 두 회원이 못 씀
    UNIQUE (user_id, provider)               -- 회원마다 수단별 하나
);

-- ─────────── 알림 스위치 (이메일 · 디스코드 DM) ───────────
-- 줄이 없으면 settings.ts 의 기본값. 사이트 알림은 스위치와 상관없이 항상 쌓임.
CREATE TABLE alert_prefs (
    user_id    uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    kind       text        NOT NULL CHECK (kind IN ('APPLY', 'RESULT', 'WAR', 'POSTING', 'NOTICE', 'REPORT')),
    email      boolean     NOT NULL,
    dm         boolean     NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, kind)
);

CREATE TRIGGER trg_alert_prefs_updated BEFORE UPDATE ON alert_prefs
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- ─────────── 업로드 (공용 POST /api/uploads) ───────────
-- 파일은 S3 호환 저장소, 여기는 기록만. 인증 서류는 is_private = true → 관리자만 서명 URL.
CREATE TABLE uploads (
    id            uuid        PRIMARY KEY DEFAULT uuidv7(),
    owner_user_id uuid        NOT NULL REFERENCES users (id),
    purpose       text        NOT NULL CHECK (purpose IN (
                                  'AVATAR', 'HIGHLIGHT', 'ORG_LOGO', 'VERIFY_DOC',
                                  'POSTING_IMAGE', 'RECRUIT_IMAGE', 'BANNER', 'WAR_SHOT')),
    storage_key   text        NOT NULL UNIQUE,
    is_private    boolean     NOT NULL DEFAULT false,
    content_type  text        NOT NULL,
    size_bytes    bigint      NOT NULL CHECK (size_bytes > 0),
    width         int         CHECK (width > 0),     -- 이미지만 (클랜 홍보 이미지는 원본 비율 그대로)
    height        int         CHECK (height > 0),
    created_at    timestamptz NOT NULL DEFAULT now(),
    CHECK (purpose <> 'VERIFY_DOC' OR is_private)    -- 인증 서류는 반드시 비공개
);

CREATE INDEX idx_uploads_owner ON uploads (owner_user_id, created_at DESC);
