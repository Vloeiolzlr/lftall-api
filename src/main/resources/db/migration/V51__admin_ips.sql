-- 관리자가 쓰는 IP (2026-12-15 결정). 이 IP 로 들어온 방문 · 조회는 통계와 조회수에서 뺌.
-- 관리자 계정으로 관리자 API 나 사이트를 쓸 때 자동으로 기억, 마지막으로 본 뒤 30일이 지나면 VisitPurgeJob 이 지움.
-- 운영자 본인 IP 라 원문으로 저장 (관리자 화면에서 보고 지울 수 있게)
CREATE TABLE admin_ips (
    ip            inet        PRIMARY KEY,
    first_seen_at timestamptz NOT NULL DEFAULT now(),
    last_seen_at  timestamptz NOT NULL DEFAULT now()
);
