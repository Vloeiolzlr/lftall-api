-- V7: 로그인 세션 (2단계 인증)
-- 쿠키 lftall_session 의 값 = 랜덤 토큰. DB 에는 SHA-256 해시만 저장 (DB 가 새도 토큰은 못 씀).
-- 유효기간 30일, 쓸 때마다 연장 (매 요청마다 쓰지 않도록 앱이 1시간에 한 번만 갱신).
-- 로그아웃 · 정지 · 탈퇴 = 줄 삭제 → 바로 끊김.

CREATE TABLE sessions (
    id           uuid        PRIMARY KEY DEFAULT uuidv7(),
    user_id      uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token_hash   bytea       NOT NULL UNIQUE CHECK (octet_length(token_hash) = 32),
    created_at   timestamptz NOT NULL DEFAULT now(),
    last_used_at timestamptz NOT NULL DEFAULT now(),
    expires_at   timestamptz NOT NULL,
    user_agent   text,
    ip           inet,
    CHECK (expires_at > created_at)
);

-- 회원의 세션 모두 끊기 (정지 · 탈퇴 · 비밀번호 변경)
CREATE INDEX idx_sessions_user    ON sessions (user_id);
-- 만료된 세션 정리 작업
CREATE INDEX idx_sessions_expires ON sessions (expires_at);

-- last_used_at · expires_at 갱신이 잦음 → HOT 업데이트 여유 + autovacuum 자주
ALTER TABLE sessions SET (
    fillfactor = 90,
    autovacuum_vacuum_scale_factor = 0.05,
    autovacuum_analyze_scale_factor = 0.05
);
