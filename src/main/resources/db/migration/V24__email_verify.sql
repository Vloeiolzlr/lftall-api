-- V24: 이메일 가입 인증 (#104)
-- 이메일 가입은 메일로 받은 6자리 코드를 넣어야 끝남. 예전 이메일 가입 회원은 다음 로그인 때 한 번 인증.
-- 코드는 DB 에 해시만 (이메일과 함께 SHA-256). 10분 · 1회용 · 5번 틀리면 끝.

ALTER TABLE users ADD COLUMN email_verified_at timestamptz;

-- 구글 · 디스코드로만 가입한 회원(비밀번호 없음) · 관리자(초대 메일 링크로 가입)는 이미 이메일을 확인한 것으로
UPDATE users SET email_verified_at = created_at WHERE password_hash IS NULL OR role = 'ADMIN';

CREATE TABLE email_codes (
    id         uuid        PRIMARY KEY DEFAULT uuidv7(),
    email      citext      NOT NULL,
    purpose    text        NOT NULL CHECK (purpose IN ('SIGNUP', 'LOGIN')),
    code_hash  bytea       NOT NULL CHECK (octet_length(code_hash) = 32),
    attempts   int         NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    used_at    timestamptz,
    CHECK (expires_at > created_at)
);

-- 이메일별 최근 코드 (1분에 한 번 · 하루 10번 · 예전 코드 지우기)
CREATE INDEX idx_email_codes_email ON email_codes (email, purpose, created_at);
