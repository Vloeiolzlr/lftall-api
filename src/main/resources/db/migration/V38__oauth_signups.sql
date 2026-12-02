-- V38: 소셜 첫 가입 대기 (#154)
-- 구글 · 디스코드로 처음 들어오면 계정을 바로 만들지 않고 여기 잠깐 둠 → 프론트 /signup/social 에서 회원 종류 · 이름 · 약관을 고르면 가입.
-- 쿠키 lftall_oauth_signup 값 = 랜덤 토큰, DB 에는 SHA-256 해시만 (sessions 와 같은 방식). 30분 지나면 못 씀, 매일 정리.

CREATE TABLE oauth_signups (
    id               uuid        PRIMARY KEY DEFAULT uuidv7(),
    token_hash       bytea       NOT NULL UNIQUE CHECK (octet_length(token_hash) = 32),
    provider         text        NOT NULL CHECK (provider IN ('GOOGLE', 'DISCORD')),
    provider_user_id text        NOT NULL,
    email            text        NOT NULL,
    email_verified   boolean     NOT NULL,
    name             text,
    handle           text,
    role             text        CHECK (role IN ('PLAYER', 'ORG', 'HOST')), -- 가입 화면에서 미리 고른 값 (처음 선택값)
    created_at       timestamptz NOT NULL DEFAULT now(),
    expires_at       timestamptz NOT NULL,
    CHECK (expires_at > created_at)
);

-- 정리 작업
CREATE INDEX idx_oauth_signups_expires ON oauth_signups (expires_at);
