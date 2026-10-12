-- 4-4 클랜원 모집 글 (#23): 삭제는 숨김 처리 — 모집 글로 들어온 가입 신청(requests.recruit_id)이 기록으로 남아야 해서
-- 지운 글은 목록 · 상세 · 관리 탭 어디에도 안 보임 (404)
ALTER TABLE clan_recruits ADD COLUMN deleted_at timestamptz;

-- 목록 인덱스에 "안 지운 글" 조건 추가
DROP INDEX idx_clan_recruits_list;
CREATE INDEX idx_clan_recruits_list ON clan_recruits (posted_at DESC)
    WHERE status = 'OPEN' AND hidden_at IS NULL AND deleted_at IS NULL;

-- 클랜당 게시 중(OPEN) 글은 1개 (2026-10-12 결정)
CREATE UNIQUE INDEX uq_clan_recruits_open ON clan_recruits (clan_id)
    WHERE status = 'OPEN' AND deleted_at IS NULL;

-- 관리 탭 "마감 시각" (MyRecruitRow.at) — updated_at 은 조회수만 올라도 바뀌어서 따로 둠
ALTER TABLE clan_recruits ADD COLUMN closed_at timestamptz;
