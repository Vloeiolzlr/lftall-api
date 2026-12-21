-- 비회원 지원 (#231, 2026-12-21 결정). 구단이 공고 지원 링크를 밖에 붙이면 로그인 없이 구단 질문만 답해서 지원.
-- 비회원 지원: player_user_id 없음 · guest = true · 스냅샷은 지원 포지션만. 취소 · 결과 알림 없음.
-- 공고 마감 90일 뒤 줄째 삭제 (ApplyAnswerPurgeJob). 질문 없는 공고는 비회원 지원 불가.
-- 장난 지원 막기: 같은 IP 10분 3번 · 하루 20번 (업로드는 10분 10개 · 하루 50개).
-- IP 는 원문을 저장하지 않고 하루마다 바뀌는 무작위 값으로 해시 (site_visit_salts, 하루 지나면 지워짐 → 되돌릴 수 없음),
-- 이틀 지나면 해시도 비움.

ALTER TABLE applications ALTER COLUMN player_user_id DROP NOT NULL;
ALTER TABLE applications ADD COLUMN guest boolean NOT NULL DEFAULT false;
ALTER TABLE applications ADD COLUMN guest_ip_hash bytea;
ALTER TABLE applications ADD CONSTRAINT ck_applications_guest
    CHECK ((guest AND player_user_id IS NULL) OR (NOT guest AND player_user_id IS NOT NULL));
CREATE INDEX idx_applications_guest_ip ON applications (guest_ip_hash, applied_at) WHERE guest_ip_hash IS NOT NULL;

-- 비회원이 올린 지원서 파일: owner_user_id 없음 (APPLY_FILE 만)
ALTER TABLE uploads ALTER COLUMN owner_user_id DROP NOT NULL;
ALTER TABLE uploads ADD COLUMN guest_ip_hash bytea;
ALTER TABLE uploads ADD CONSTRAINT ck_uploads_guest
    CHECK (owner_user_id IS NOT NULL OR purpose = 'APPLY_FILE');
CREATE INDEX idx_uploads_guest_ip ON uploads (guest_ip_hash, created_at) WHERE guest_ip_hash IS NOT NULL;
