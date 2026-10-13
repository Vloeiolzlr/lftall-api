-- V18: 회원 본인 탈퇴 · 30일 뒤 개인정보 삭제 (6-9, #53)
-- 탈퇴 대기(WITHDRAWING) 30일이 지나면 매일 작업이 개인정보를 지우고 DELETED 로 바꿈 (2026-10-13 결정).
-- 회원 줄은 남김: 대전 결과 · 신고 · 제재 · 처리 기록이 이 회원을 가리키고 있어서.
-- 이메일은 deleted-<id>@deleted.invalid 로 바꿔서 같은 이메일로 다시 가입할 수 있음.

ALTER TABLE users ADD COLUMN deleted_at timestamptz;

ALTER TABLE users DROP CONSTRAINT users_status_check;
ALTER TABLE users ADD CONSTRAINT users_status_check
    CHECK (status IN ('ACTIVE', 'SUSPENDED', 'WITHDRAWING', 'DELETED'));

ALTER TABLE users ADD CONSTRAINT ck_users_deleted CHECK ((status = 'DELETED') = (deleted_at IS NOT NULL));

-- 삭제 작업: 30일 지난 탈퇴 대기 회원 찾기
CREATE INDEX idx_users_withdrawing ON users (withdraw_requested_at) WHERE status = 'WITHDRAWING';
