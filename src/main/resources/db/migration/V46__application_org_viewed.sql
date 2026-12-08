-- 구단 지원 확인 개선 (#181, 2026-12-09 결정)
-- org_viewed_at = 구단이 지원자 화면(GET /api/org/postings/{id}/applications)을 처음 열어 이 지원을 본 시각 (관리자 지원서 창에 보임)
-- review_reminded_at = 7일 넘게 「검토 중」이라 구단에 "검토 안 한 지원" 알림을 보낸 시각 (지원마다 한 번만)
ALTER TABLE applications ADD COLUMN org_viewed_at timestamptz;
ALTER TABLE applications ADD COLUMN review_reminded_at timestamptz;

-- 7일 알림 작업이 찾는 줄 (검토 중 · 취소 안 함 · 아직 안 보냄)
CREATE INDEX idx_applications_review_remind ON applications (applied_at)
    WHERE status = 'REVIEW' AND canceled_at IS NULL AND review_reminded_at IS NULL;
