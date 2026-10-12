-- V14: 관리자 로그인 2단계 인증 (6-1, #37)
-- 비밀번호가 맞으면 5분짜리 1회용 challenge 를 주고, 인증 앱 6자리 코드까지 맞아야 세션을 만듦.
-- 처음 로그인(2단계 인증 등록 전)이면 새 비밀 키를 challenge 에 잠깐 들고 있다가 코드가 맞으면 admin_accounts 로 옮김.
-- 비밀 키는 암호화된 값만 저장 (키는 env ADMIN_TOTP_KEY).

CREATE TABLE admin_login_challenges (
    id           uuid        PRIMARY KEY DEFAULT uuidv7(),
    admin_id     uuid        NOT NULL REFERENCES admin_accounts (id),
    token_hash   bytea       NOT NULL UNIQUE CHECK (octet_length(token_hash) = 32),   -- SHA-256, 원본은 응답에만
    setup_secret text,                                                               -- 등록 중인 새 비밀 키 (암호화)
    attempts     int         NOT NULL DEFAULT 0 CHECK (attempts >= 0),               -- 5번 틀리면 줄 삭제
    created_at   timestamptz NOT NULL DEFAULT now(),
    expires_at   timestamptz NOT NULL,
    CHECK (expires_at > created_at)
);

CREATE INDEX idx_admin_login_challenges_admin ON admin_login_challenges (admin_id);

-- 한 번 쓴 코드 다시 못 쓰게: 마지막으로 통과한 30초 칸 번호
ALTER TABLE admin_accounts ADD COLUMN totp_last_step bigint;
