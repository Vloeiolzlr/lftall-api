-- V19: 비밀번호 찾기 (7-11, #69)
-- 메일 링크의 token = 랜덤 값. DB 에는 SHA-256 해시만 (세션 V7 과 같은 방식).
-- 30분 · 1회용: 쓰면 used_at 기록. 새로 요청하면 안 쓴 예전 링크는 지움.
-- 구글 · 디스코드 계정(비밀번호 없음)도 이 링크로 비밀번호를 만들 수 있음.

CREATE TABLE password_resets (
    id         uuid        PRIMARY KEY DEFAULT uuidv7(),
    user_id    uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token_hash bytea       NOT NULL UNIQUE CHECK (octet_length(token_hash) = 32),
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    used_at    timestamptz,
    CHECK (expires_at > created_at)
);

-- 회원별 최근 요청 (1분에 한 번만 보내기) · 예전 링크 지우기
CREATE INDEX idx_password_resets_user ON password_resets (user_id, created_at);
