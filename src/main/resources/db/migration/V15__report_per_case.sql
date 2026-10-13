-- V15: 신고 다시 하기 (6-3, #41)
-- 같은 사람이 같은 대상을 "평생 1번" → "미처리 묶음 안에서만 1번" 으로 바꿈.
-- 묶음이 처리(CLOSED)되면 같은 사람이 다른 사유로 다시 신고할 수 있음 (2026-10-13 결정).

ALTER TABLE reports DROP CONSTRAINT reports_kind_target_id_reporter_user_id_key;

-- 한 묶음에 같은 신고자는 한 번 (중복 신고 409 · GET /api/reports/mine)
ALTER TABLE reports ADD CONSTRAINT uq_reports_case_reporter UNIQUE (case_id, reporter_user_id);
