-- V16: 처리 기록을 대상별로 읽기 (6-6 공고 관리, #47)
-- 관리자 공고 관리의 이력(history) · 숨긴 관리자(hidden.by)를 audit_log 에서 읽음 (2026-10-13 결정, 새 테이블 없음).
-- 부모 표에 만들면 모든 월 파티션에 같은 인덱스가 생김.

CREATE INDEX idx_audit_log_target ON audit_log (target_type, target_id, at DESC);
